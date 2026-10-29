package com.smartrecruit.job.service.impl;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.job.budget.CrawlBudgetService;
import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.client.BossApiClient;
import com.smartrecruit.job.platform.PlatformScraperRegistry;
import com.smartrecruit.job.platform.collector.BossPlatformScraper;
import com.smartrecruit.job.platform.collector.LiepinPlatformScraper;
import com.smartrecruit.job.platform.collector.ZhilianPlatformScraper;
import com.smartrecruit.job.credibility.CredibilityPersistenceService;
import com.smartrecruit.job.dto.BossJobItem;
import com.smartrecruit.job.dto.JdBackfillRequest;
import com.smartrecruit.job.dto.JdBackfillResponse;
import com.smartrecruit.job.dto.JdBackfillTarget;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import com.smartrecruit.job.mapper.SkillTagMapper;
import com.smartrecruit.job.mapper.SpiderLogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * T120 的单元测试：<b>猎聘存量补 JD 走"按库里的 job_id 直取"，不重搜</b>。
 *
 * <h3>这里测的是"有没有花搜索"和"三种出口分别落到哪"</h3>
 * 真采集要打猎聘详情页（3~5s 一条）且消耗对方站点的请求额度 —— 那种验证在验收里手动跑
 * （{@code POST /api/job/admin/jobs/backfill-jd}），不该进 {@code mvn test}。
 *
 * <h3>四条断言各自防的是什么</h3>
 * <ol>
 *   <li><b>一条搜索都不发</b>（{@code searchCalls == 0}）—— 这是本单的全部意义。
 *       以前猎聘走的是"标题 + 公司名各搜 1 页、找到同 URL 才算命中"，既白花搜索额度，
 *       又会把"搜不出来"误报成"岗位已下架"。</li>
 *   <li><b>n 条详情恰好 n-1 次等待</b>（{@code pauseLiepin} 4 次 / 5 条）—— 顺带把
 *       "用的是猎聘 3~5s 档、不是 BOSS 的 15~25s 档"钉住：如果谁把它改回
 *       {@code pause(...)}，这条断言仍然会过（都是同一个 mock），所以另有
 *       {@code verify(detailPacer, never()).pause(anyString())} 一起断言。</li>
 *   <li><b>ID 抽不出来时一个请求都不发</b>（{@code detailCalls == 0}）—— 工单原文
 *       "抽不出来 → notFound，不消耗详情额度"。</li>
 *   <li><b>NOT_FOUND 记 notFound 而不是 failed</b> —— 岗位下架是数据损耗，不是故障；
 *       混进 failed 会让"失败"这个数字失去报警意义（T113 拆过一次，这里是同一口径）。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
class JdBackfillT120Test {

    /**
     * T147：回填提交前会先「预占」每日页数额度。
     *
     * <p>这里给个 mock（返回 null = 没有预占）：本类验的是回填本身的编排与判据，
     * 不该因为额度服务的真实实现而变慢/连库。**这不是把额度关掉** ——
     * 额度自身的规则由 {@code CrawlBudgetT147Test} 与真库并发用例单独覆盖。
     */
    @Mock
    private CrawlBudgetService crawlBudgetService;

    @Mock
    private BossApiClient bossApiClient;
    @Mock
    private JobMapper jobMapper;
    @Mock
    private JobSkillMapper jobSkillMapper;
    @Mock
    private SkillTagMapper skillTagMapper;
    @Mock
    private SpiderLogMapper spiderLogMapper;
    @Mock
    private CredibilityPersistenceService credibilityPersistence;
    @Mock
    private JobCacheService jobCache;
    @Mock
    private DetailPacer detailPacer;
    @Spy
    private JdBackfillTaskRegistry taskRegistry = new JdBackfillTaskRegistry();
    @Spy
    private ObjectMapper objectMapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @InjectMocks
    private JobIngestServiceImpl service;

    /**
     * T151：平台注册表。生产里由 Spring 构造注入；这里用<b>同一个 mock 的 BossApiClient</b>
     * 组一个<b>真实</b>的注册表（含三个真实适配器）——
     * 于是既有的 {@code bossApiClient.searchWithPageGuard} / {@code detailBySecurityId} /
     * {@code detailByPlatformId} 桩仍然被真实调用，本类所有断言一个字都不改。
     *
     * <p>刻意不 mock 注册表本身：正常化（{@code zhipin→boss}）与查表就在被测链路上，
     * mock 掉等于把这段一起跳过了。
     */
    @Mock
    private PlatformScraperRegistry scraperRegistry;

    @BeforeEach
    void wireScraperRegistryT151() {
        PlatformScraperRegistry real = new PlatformScraperRegistry(List.of(
                new BossPlatformScraper(bossApiClient, detailPacer),
                new LiepinPlatformScraper(bossApiClient, detailPacer),
                new ZhilianPlatformScraper(bossApiClient)));
        // lenient：不是每个用例都走搜索或详情分支，严格模式下会报"多余打桩"。
        lenient().when(scraperRegistry.require(any())).thenAnswer(inv ->
                real.require(inv.getArgument(0)));
    }

    /** 与 T113 同一段正文：含「岗位职责」且远超 80 字符，能过 isJdLike 两道判定。 */
    private static final String JD_TEXT = "岗位职责：\n1、负责招聘平台后端服务的设计与开发；\n"
            + "2、参与数据采集链路与清洗规则的实现；\n3、配合前端完成接口联调与性能优化。\n"
            + "任职要求：熟悉 Java / Spring Boot / MySQL，有微服务经验者优先。";

    private static final String GONE_MESSAGE = "详情未取到：NOT_FOUND：职位不存在或已下线";

    @Test
    @DisplayName("T120-1 五条猎聘：零次搜索 + 五次详情 + 三条成功 + 两条已下线（不是失败）")
    void liepinUsesStoredJobIdWithoutAnySearch() {
        List<JdBackfillTarget> targets = new ArrayList<>();
        targets.add(liepin(429L, "1985458557", "https://www.liepin.com/job/1985458557.shtml"));
        targets.add(liepin(430L, "1986057445", "https://www.liepin.com/job/1986057445.shtml"));
        targets.add(liepin(431L, "80536725", "https://www.liepin.com/a/80536725.shtml"));
        targets.add(liepin(432L, "1986021465", "https://www.liepin.com/job/1986021465.shtml"));
        targets.add(liepin(433L, "1986166433", "https://www.liepin.com/job/1986166433.shtml"));
        given(jobMapper.selectJdBackfillBySource("liepin", true, 80, 5)).willReturn(targets);

        // 429 / 431 这两条在平台上已经没了；其余三条给正文
        given(bossApiClient.detailByPlatformId(anyString(), anyString(), any()))
                .willAnswer(invocation -> {
                    String jobId = invocation.getArgument(1);
                    if ("1985458557".equals(jobId) || "80536725".equals(jobId)) {
                        throw new IllegalStateException(GONE_MESSAGE);
                    }
                    return item(JD_TEXT);
                });
        given(jobMapper.backfillJdById(any(), anyString(), anyString(), anyInt())).willReturn(1);

        JdBackfillResponse response = service.backfillJd(request("liepin", 5));

        // ① 本单的核心：一次搜索都没有
        assertEquals(0, response.getSearchCalls(), "猎聘直取不许发任何搜索");
        assertTrue(response.getSearchedQueries().isEmpty());
        verify(bossApiClient, times(0)).search(any(), anyString());

        // ② 只给目标打详情，每条一次
        assertEquals(5, response.getDetailCalls());
        verify(bossApiClient, times(5)).detailByPlatformId(eq("liepin"), anyString(), any());
        verify(bossApiClient, times(0)).detailBySecurityId(anyString());

        // ③ 5 条详情之间恰好 4 个空档，且走的是猎聘档（不是 BOSS 的 15~25s 档）
        verify(detailPacer, times(4)).pauseLiepin(anyString());
        verify(detailPacer, times(0)).pause(anyString());

        // ④ 出口分布：3 成功 + 2 未找到，failed 必须是 0
        assertEquals(5, response.getRequested());
        assertEquals(3, response.getUpdated());
        assertEquals(2, response.getNotFound());
        assertEquals(0, response.getFailed());
        assertEquals(0, response.getSkipped());

        // ⑤ 批次与逐条的模式都要是 direct_platform_id
        assertEquals("direct_platform_id", response.getDetailMode());
        for (JdBackfillResponse.Detail detail : response.getDetails()) {
            assertEquals("direct_platform_id", detail.getDetailMode(),
                    "逐条明细要能解释这一条走的是直取，而不是一次搜索");
            assertNotNull(detail.getElapsedMs());
        }
    }

    @Test
    @DisplayName("T120-2 库里没 ID 且 URL 抽不出：记 notFound，一个详情请求都不发")
    void noJobIdMeansNotFoundWithoutSpendingQuota() {
        // 一条完全抽不出（URL 是列表页），一条连 URL 都没有
        List<JdBackfillTarget> targets = List.of(
                liepin(900L, null, "https://www.liepin.com/zhaopin/"),
                liepin(901L, "  ", null));
        given(jobMapper.selectJdBackfillBySource("liepin", true, 80, 5)).willReturn(targets);

        JdBackfillResponse response = service.backfillJd(request("liepin", 5));

        assertEquals(0, response.getSearchCalls());
        assertEquals(0, response.getDetailCalls(), "抽不出 ID 就不许发请求");
        assertEquals(2, response.getNotFound());
        assertEquals(0, response.getFailed());
        assertEquals(0, response.getUpdated());
        verifyNoInteractions(bossApiClient);
    }

    @Test
    @DisplayName("T120-3 重复调用：已有 JD 全 skipped，采集端一次都不碰（幂等）")
    void secondRunSkipsEverything() {
        List<JdBackfillTarget> targets = List.of(
                liepin(429L, "1985458557", "https://www.liepin.com/job/1985458557.shtml", 836),
                liepin(430L, "1986057445", "https://www.liepin.com/job/1986057445.shtml", 906));
        given(jobMapper.selectJdBackfillBySource("liepin", true, 80, 5)).willReturn(targets);

        JdBackfillResponse response = service.backfillJd(request("liepin", 5));

        assertEquals(2, response.getSkipped());
        assertEquals(0, response.getUpdated());
        assertEquals(0, response.getSearchCalls());
        assertEquals(0, response.getDetailCalls());
        verifyNoInteractions(bossApiClient);
        // skipped 是在第一道闸（纯内存判断）里记的，没进详情阶段 → 逐条模式必须是 none
        for (JdBackfillResponse.Detail detail : response.getDetails()) {
            assertEquals("none", detail.getDetailMode());
        }
    }

    @Test
    @DisplayName("T120-4 猎聘限流（429）：记失败并立刻中止本批，不再发下一条")
    void rateLimitedAbortsBatchImmediately() {
        List<JdBackfillTarget> targets = new ArrayList<>();
        for (long id = 429; id <= 433; id++) {
            targets.add(liepin(id, "19854585" + id, "https://www.liepin.com/job/19854585" + id + ".shtml"));
        }
        given(jobMapper.selectJdBackfillBySource("liepin", true, 80, 5)).willReturn(targets);

        given(bossApiClient.detailByPlatformId(anyString(), anyString(), any()))
                .willThrow(new IllegalStateException(
                        "采集失败：HTTP 429，猎聘返回限流/挑战页（RATE_LIMITED）。请【立即停止采集，不要重试、不要并发】"));

        JdBackfillResponse response = service.backfillJd(request("liepin", 5));

        // 只发了第一条就停：限流状态下继续打只会加重封禁（铁律）
        assertEquals(1, response.getDetailCalls());
        verify(bossApiClient, times(1)).detailByPlatformId(anyString(), anyString(), any());
        assertEquals(1, response.getFailed());
        assertNotNull(response.getNote());
        assertTrue(response.getNote().contains("限流") || response.getNote().contains("风控"),
                "备注要说清是限流中断，实际=" + response.getNote());
    }

    // ==================== 辅助 ====================

    private static JdBackfillRequest request(String source, int limit) {
        JdBackfillRequest request = new JdBackfillRequest();
        request.setSource(source);
        request.setLimit(limit);
        request.setOnlyMissing(true);
        return request;
    }

    private static JdBackfillTarget liepin(Long id, String sourceJobId, String sourceUrl) {
        return liepin(id, sourceJobId, sourceUrl, 0);
    }

    private static JdBackfillTarget liepin(Long id, String sourceJobId, String sourceUrl, int jdLen) {
        JdBackfillTarget target = new JdBackfillTarget();
        target.setId(id);
        target.setSource("liepin");
        target.setTitle("Java开发工程师");
        target.setCompanyName("测试公司");
        target.setCity("广州黄埔区");
        target.setSourceUrl(sourceUrl);
        target.setSourceJobId(sourceJobId);
        target.setJdLen(jdLen);
        return target;
    }

    private static BossJobItem item(String jd) {
        BossJobItem item = new BossJobItem();
        item.setTitle("Java开发工程师");
        item.setCompany("测试公司");
        item.setDescription(jd);
        return item;
    }
}
