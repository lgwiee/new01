package com.smartrecruit.job.service.impl;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.job.budget.CrawlBudgetService;
import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.client.BossApiClient;
import com.smartrecruit.job.credibility.CredibilityPersistenceService;
import com.smartrecruit.job.dto.BossJobItem;
import com.smartrecruit.job.dto.JdBackfillRequest;
import com.smartrecruit.job.dto.JdBackfillResponse;
import com.smartrecruit.job.dto.JdBackfillTarget;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import com.smartrecruit.job.mapper.SkillTagMapper;
import com.smartrecruit.job.mapper.SpiderLogMapper;
import com.smartrecruit.job.platform.PlatformScraperRegistry;
import com.smartrecruit.job.platform.collector.BossPlatformScraper;
import com.smartrecruit.job.platform.collector.LiepinPlatformScraper;
import com.smartrecruit.job.platform.collector.ZhilianPlatformScraper;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * T163（二）：补 JD 时<b>库里已有 {@code security_id} 就直接取详情，跳过 locate 搜索</b>。
 *
 * <h3>这一组断言锁的是什么</h3>
 * <ol>
 *   <li><b>{@code searchCalls == 0}</b> —— 本单的全部意义。以前 BOSS 每批要"标题搜一页
 *       + 公司名搜一页"，而搜不搜得到由平台决定：实测三批 updated 4/1/0、
 *       notFound 15/18/19（约 13% 命中）。有键之后这一步就不该再发生。</li>
 *   <li><b>{@code detailCalls == 目标条数}</b> —— 省掉的是搜索，不是详情。
 *       如果这条断言变成 0，说明"跳过搜索"被写成了"整条跳过"（功能其实是坏的）。</li>
 *   <li><b>没有 security_id 的行仍然走老路</b> —— 存量 519 条 boss 行全是 NULL，
 *       它们不能被"新路径"顺手扔掉。兼容性就靠这一条。</li>
 *   <li><b>{@code notFound} 与 {@code skipped} 不混</b> —— 平台明确说岗位没了记 notFound；
 *       skipped 只表示"已有 JD / 处理期间被别人补过"。两个数字混起来，
 *       "13% 命中率"这件事就再也量不出来了。</li>
 * </ol>
 *
 * <p>真采集要打 BOSS 详情（15~25s 一条且消耗风控额度），不该进 {@code mvn test}；
 * 这里用适配器桩验编排与计数口径，真实链路的那一次验收见 T163 报告 §验收 3。
 */
@ExtendWith(MockitoExtension.class)
class JdBackfillT163Test {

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
    @Mock
    private PlatformScraperRegistry scraperRegistry;

    @InjectMocks
    private JobIngestServiceImpl service;

    @BeforeEach
    void wireScraperRegistry() {
        PlatformScraperRegistry real = new PlatformScraperRegistry(List.of(
                new BossPlatformScraper(bossApiClient, detailPacer),
                new LiepinPlatformScraper(bossApiClient, detailPacer),
                new ZhilianPlatformScraper(bossApiClient)));
        lenient().when(scraperRegistry.require(any())).thenAnswer(inv ->
                real.require(inv.getArgument(0)));
    }

    private static final String JD_TEXT = "岗位职责：\n1、负责招聘平台后端服务的设计与开发；\n"
            + "2、参与数据采集链路与清洗规则的实现；\n3、配合前端完成接口联调与性能优化。\n"
            + "任职要求：熟悉 Java / Spring Boot / MySQL，有微服务经验者优先。";

    private static final String GONE_MESSAGE = "详情未取到：NOT_FOUND：职位不存在或已下线";

    @Test
    @DisplayName("T163-1 十条 boss 全有 security_id：searchCalls=0、detailCalls=10、updated=10")
    void allTargetsWithSecurityIdSkipLocateEntirely() {
        List<JdBackfillTarget> targets = new ArrayList<>();
        for (long id = 1; id <= 10; id++) {
            targets.add(boss(id, "security-" + id, null));
        }
        given(jobMapper.selectJdBackfillBySource("boss", true, 80, 10)).willReturn(targets);
        given(bossApiClient.detailBySecurityId(anyString())).willAnswer(inv -> item(JD_TEXT));
        given(jobMapper.backfillJdById(any(), anyString(), anyString(), anyInt())).willReturn(1);

        JdBackfillResponse response = service.backfillJd(request("boss", 10));

        // ① 本单核心：一次搜索都不发（searchCalls=0 / searchedQueries 为空）
        assertEquals(0, response.getSearchCalls(), "有 security_id 就不许再搜");
        assertTrue(response.getSearchedQueries().isEmpty(), "搜过的关键词应当一个都没有");
        verify(bossApiClient, never()).search(any(), anyString());

        // ② 省的是搜索，不是详情：10 条目标 → 10 次详情
        assertEquals(10, response.getDetailCalls());
        verify(bossApiClient, times(10)).detailBySecurityId(anyString());
        // BOSS 档位：n 条详情 = n-1 次等待
        verify(detailPacer, times(9)).pause(anyString());

        // ③ 十条全部写入
        assertEquals(10, response.getRequested());
        assertEquals(10, response.getUpdated());
        assertEquals(0, response.getNotFound());
        assertEquals(0, response.getFailed());
        assertEquals("direct_security_id", response.getDetailMode());
        for (JdBackfillResponse.Detail detail : response.getDetails()) {
            assertEquals("direct_security_id", detail.getDetailMode(),
                    "逐条明细也要能解释'这一条是直连的'，否则对账时看不出区别");
        }
    }

    @Test
    @DisplayName("T163-2 混合批次：有键的直连、没键的仍走老路（兼容存量 NULL 行）")
    void mixedBatchKeepsLegacyPathForRowsWithoutSecurityId() {
        JdBackfillTarget withKey1 = boss(11L, "security-11", null);
        JdBackfillTarget withKey2 = boss(12L, "security-12", null);
        // 存量行：T163 之前入库，这一列是 NULL —— 只能按标题重搜
        JdBackfillTarget legacy = boss(13L, null, "https://www.zhipin.com/job_detail/legacy13.html");
        given(jobMapper.selectJdBackfillBySource("boss", true, 80, 10))
                .willReturn(List.of(withKey1, withKey2, legacy));
        given(bossApiClient.detailBySecurityId(anyString())).willAnswer(inv -> item(JD_TEXT));
        // 老路：搜一次没命中 → 记 notFound（不是 failed）
        given(bossApiClient.search(any(), anyString())).willReturn(List.of());
        given(jobMapper.backfillJdById(any(), anyString(), anyString(), anyInt())).willReturn(1);

        JdBackfillResponse response = service.backfillJd(request("boss", 10));

        // 直连的两条：2 次详情、0 次搜索
        assertEquals(2, response.getDetailCalls());
        verify(bossApiClient, times(2)).detailBySecurityId(anyString());
        // 老路的那条：发起了定位搜索（最多 2 次：标题 + 公司名），且没进详情
        assertTrue(response.getSearchCalls() >= 1, "没有 security_id 的行必须回退到重搜");
        assertEquals(2, response.getUpdated());
        assertEquals(1, response.getNotFound(), "老路搜不到 → notFound，不是 skipped");
        assertEquals(0, response.getSkipped());
        assertEquals(0, response.getFailed());
    }

    @Test
    @DisplayName("T163-3 直连遇到 404：记 notFound（岗位下架是数据损耗，不是 failed）")
    void goneDetailIsNotFoundNotFailed() {
        given(jobMapper.selectJdBackfillBySource("boss", true, 80, 10))
                .willReturn(List.of(boss(21L, "security-21", null)));
        given(bossApiClient.detailBySecurityId(anyString())).willThrow(new IllegalStateException(GONE_MESSAGE));

        JdBackfillResponse response = service.backfillJd(request("boss", 10));

        assertEquals(0, response.getSearchCalls());
        assertEquals(1, response.getDetailCalls());
        assertEquals(1, response.getNotFound());
        assertEquals(0, response.getFailed(), "记 failed 会让'失败'这个报警数字被一批死号拉高");
        assertEquals(0, response.getUpdated());
        assertEquals("direct_security_id", response.getDetails().get(0).getDetailMode());
    }

    @Test
    @DisplayName("T163-4 已有 JD 的目标：skipped，一个请求都不发（口径不与 notFound 混）")
    void rowsWithJdAreSkippedWithoutAnyRequest() {
        JdBackfillTarget done = boss(31L, "security-31", null);
        done.setJdLen(836);
        given(jobMapper.selectJdBackfillBySource("boss", true, 80, 10)).willReturn(List.of(done));

        JdBackfillResponse response = service.backfillJd(request("boss", 10));

        assertEquals(1, response.getSkipped());
        assertEquals(0, response.getNotFound());
        assertEquals(0, response.getSearchCalls());
        assertEquals(0, response.getDetailCalls());
        verify(bossApiClient, never()).detailBySecurityId(anyString());
        verify(bossApiClient, never()).search(any(), anyString());
    }

    @Test
    @DisplayName("T163-5 限流：直连路径也要立刻停批（不在风控状态下继续打）")
    void riskControlAbortsSecurityIdPath() {
        given(jobMapper.selectJdBackfillBySource("boss", true, 80, 10)).willReturn(List.of(
                boss(41L, "security-41", null),
                boss(42L, "security-42", null)));
        given(bossApiClient.detailBySecurityId(anyString())).willThrow(new IllegalStateException(
                "采集失败：HTTP 429，BOSS 返回限流/挑战页（RATE_LIMITED）。请【立即停止采集，不要重试、不要并发】"));

        JdBackfillResponse response = service.backfillJd(request("boss", 10));

        assertEquals(1, response.getDetailCalls(), "只许打第一条，然后中止");
        verify(bossApiClient, times(1)).detailBySecurityId(anyString());
        assertEquals(1, response.getFailed());
    }

    // ==================== 辅助 ====================

    private static JdBackfillRequest request(String source, int limit) {
        JdBackfillRequest request = new JdBackfillRequest();
        request.setSource(source);
        request.setLimit(limit);
        request.setOnlyMissing(true);
        return request;
    }

    private static JdBackfillTarget boss(Long id, String securityId, String sourceUrl) {
        JdBackfillTarget target = new JdBackfillTarget();
        target.setId(id);
        target.setSource("boss");
        target.setTitle("Java开发工程师");
        target.setCompanyName("测试公司");
        target.setCity("长沙岳麓区");
        target.setSourceUrl(sourceUrl == null ? "https://www.zhipin.com/job_detail/" + id + ".html" : sourceUrl);
        target.setSourceJobId(String.valueOf(id));
        target.setSecurityId(securityId);
        target.setJdLen(0);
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
