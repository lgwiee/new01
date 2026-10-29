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
import com.smartrecruit.job.client.CollectorDetailException;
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
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * T123 的单元测试：<b>把"平台已过期"落成下架</b>，并且证明三道闸真的拦得住。
 *
 * <h3>为什么这一单的测试非写不可</h3>
 * 这单会改 {@code job.status} —— 判错的代价不是"少补了几条 JD"，而是
 * <b>把在招岗位从列表里藏起来</b>，而 T102 明确"不自动恢复上线"，
 * 藏错了只能人去库里捞。所以防守逻辑必须是<b>可断言的</b>，不能只在注释里成立。
 *
 * <h3>测的是"闸门"，不是"猎聘能不能访问"</h3>
 * 真采集要打猎聘详情页（3~5s 一条，且消耗对方站点请求额度），那种验证在验收里手动跑
 * （工单验收第 1、3 条），不进 {@code mvn test}。
 *
 * <h3>六条断言各自防的错法</h3>
 * <ol>
 *   <li><b>正例</b>：3 条 404 → 恰好一次批量 UPDATE，id 就是那 3 条，且计数口径对得上；</li>
 *   <li><b>单条 404 不许标</b>：把"连续 2 条"这道闸写没了，这条就会红；</li>
 *   <li><b>证据不足的 NOT_FOUND 不许标</b>：把 {@code isExpiredEvidence} 退化成
 *       {@code isJobGone}（只看文案）时，这条就会红 —— 那正是最危险的简化；</li>
 *   <li><b>对照探测 404 → 一条都不标 + 整批 aborted</b>：工单点名"必须实测"的那条，
 *       这里先把它钉进构建，验收再用真 HTTP 复现一遍；</li>
 *   <li><b>NOT_FOUND 不算"连续失败"</b>：过期扎堆时不许在第 2 条就掐断整批
 *       （否则后面的活岗位全白丢，而那才是真正能补到 JD 的那些）；</li>
 *   <li><b>挑不出对照就不标</b>：宁可这批不做事，也不在没有反证的情况下动 status。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
class JdBackfillT123Test {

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
     * 组一个<b>真实</b>的注册表，既有桩（{@code detailByPlatformId} 抛 404 / 返回正文）
     * 仍然被真实调用，本类关于"标不标下架"的断言一个字都不改。
     */
    @Mock
    private PlatformScraperRegistry scraperRegistry;

    @BeforeEach
    void wireScraperRegistryT151() {
        PlatformScraperRegistry real = new PlatformScraperRegistry(java.util.List.of(
                new BossPlatformScraper(bossApiClient, detailPacer),
                new LiepinPlatformScraper(bossApiClient, detailPacer),
                new ZhilianPlatformScraper(bossApiClient)));
        lenient().when(scraperRegistry.require(any())).thenAnswer(inv ->
                real.require(inv.getArgument(0)));
    }

    private static final String JD_TEXT = "岗位职责：\n1、负责招聘平台后端服务的设计与开发；\n"
            + "2、参与数据采集链路与清洗规则的实现；\n3、配合前端完成接口联调与性能优化。\n"
            + "任职要求：熟悉 Java / Spring Boot / MySQL，有微服务经验者优先。";

    /** 真·过期页：采集端 200 信封 + NOT_FOUND + http_status=404（T122 实测形态）。 */
    private static CollectorDetailException expired() {
        return new CollectorDetailException(
                "详情未取到：NOT_FOUND：职位不存在或已下线/暂停招聘", "NOT_FOUND", 404, "");
    }

    // ==================== 1. 正例 ====================

    @Test
    @DisplayName("T123-1 三条 404 连成一段 + 两条成功：恰好标记那三条，notFound/failed 都是 0")
    void marksExpiredOnlyWhenTwoInARowAndProbePasses() {
        Set<String> deadIds = Set.of("1001", "1002", "1003");
        List<JdBackfillTarget> targets = List.of(
                liepin(501L, "1001"), liepin(502L, "1002"), liepin(503L, "1003"),
                liepin(504L, "1004"), liepin(505L, "1005"));
        given(jobMapper.selectJdBackfillBySource("liepin", true, 80, 5)).willReturn(targets);
        given(bossApiClient.detailByPlatformId(anyString(), anyString(), any()))
                .willAnswer(invocation -> {
                    String jobId = invocation.getArgument(1);
                    if (deadIds.contains(jobId)) {
                        throw expired();
                    }
                    return item(JD_TEXT);
                });
        given(jobMapper.backfillJdById(any(), anyString(), anyString(), anyInt())).willReturn(1);
        given(jobMapper.offlineExpiredBatch(anyList(), any(LocalDateTime.class), anyString())).willReturn(3);

        JdBackfillResponse response = service.backfillJd(request("liepin", 5));

        // ① 三条死亡 → offline；两条成功 → updated
        assertEquals(3, response.getMarkedOffline(), "三条 404 应该被标记下架");
        assertEquals(2, response.getUpdated());
        assertEquals(0, response.getNotFound(), "带 404 证据的不该再记 notFound（会重复计数）");
        assertEquals(0, response.getFailed());
        assertEquals(5, response.getRequested());
        assertEquals(5, response.getDetailCalls(), "本批 5 条直取、不到 5 条候选所以没有对照探测");

        // ② 恰好一次批量 UPDATE，且 id 就是那三条死号（顺序 = 被判过期的顺序）
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> idsCaptor = ArgumentCaptor.forClass(List.class);
        verify(jobMapper, times(1))
                .offlineExpiredBatch(idsCaptor.capture(), any(LocalDateTime.class), eq("job_expired"));
        assertEquals(List.of(501L, 502L, 503L), idsCaptor.getValue());

        // ③ 明细里那三条的 result 必须是 offline（不是 notFound / failed）
        long offlineItems = response.getDetails().stream()
                .filter(d -> JdBackfillResponse.Detail.RESULT_OFFLINE.equals(d.getResult()))
                .count();
        assertEquals(3, offlineItems);

        // ④ 下架改的是可见性 → 缓存必须失效
        verify(jobCache, times(1)).evictOnJobChange();
        verify(jobCache, times(1)).bumpPoolVersion();
    }

    // ==================== 1b. 另一种硬证据形态 ====================

    @Test
    @DisplayName("T123-1b 过期模板（HTTP 200 + template=job-expired）也算硬证据 —— 实测这批死号的主形态")
    void expiredTemplateIsAlsoHardEvidence() {
        List<JdBackfillTarget> targets = List.of(liepin(551L, "1101"), liepin(552L, "1102"));
        given(jobMapper.selectJdBackfillBySource("liepin", true, 80, 2)).willReturn(targets);
        // 2026-10-26 实测：下架但页面还在的岗位，采集端回 200 + job-expired 模板，
        // 而不是 404。只认 404 的话这条会红 —— 而那意味着整单在任何真实数据上都标不出东西。
        given(bossApiClient.detailByPlatformId(anyString(), anyString(), any()))
                .willThrow(new CollectorDetailException(
                        "详情未取到：NOT_FOUND：职位不存在或已下线/暂停招聘",
                        "NOT_FOUND", 200, "job-expired"));
        given(jobMapper.offlineExpiredBatch(anyList(), any(), anyString())).willReturn(2);

        JdBackfillResponse response = service.backfillJd(request("liepin", 2));

        assertEquals(2, response.getMarkedOffline());
        verify(jobMapper, times(1)).offlineExpiredBatch(anyList(), any(), eq("job_expired"));
        // 明细里要写清凭的是哪条证据（过期模板），不是含糊的"平台已无此岗位"
        assertTrue(response.getDetails().stream()
                        .anyMatch(d -> (d.getError() == null ? "" : d.getError()).contains("过期模板")),
                "明细要能回答「凭什么判它过期」，实际=" + response.getDetails());
    }

    // ==================== 2. 单条不够 ====================
    @Test
    @DisplayName("T123-2 只有一条 404：不标记（连续 2 条不同 id 才允许）")
    void singleExpiredIsNotEnough() {
        List<JdBackfillTarget> targets = List.of(
                liepin(601L, "2001"), liepin(602L, "2002"), liepin(603L, "2003"));
        given(jobMapper.selectJdBackfillBySource("liepin", true, 80, 3)).willReturn(targets);
        given(bossApiClient.detailByPlatformId(anyString(), anyString(), any()))
                .willAnswer(invocation -> {
                    if ("2001".equals(invocation.getArgument(1))) {
                        throw expired();
                    }
                    return item(JD_TEXT);
                });
        given(jobMapper.backfillJdById(any(), anyString(), anyString(), anyInt())).willReturn(1);

        JdBackfillResponse response = service.backfillJd(request("liepin", 3));

        assertEquals(0, response.getMarkedOffline(), "单条 404 不足以动 status");
        verify(jobMapper, never()).offlineExpiredBatch(anyList(), any(), anyString());
        // 那条必须还是"未找到"，不能凭空消失
        assertEquals(1, response.getNotFound());
    }

    // ==================== 3. 证据不足 ====================

    @Test
    @DisplayName("T123-3 NOT_FOUND 但没有 http_status=404：一律只记 notFound，绝不改库")
    void notFoundWithoutHttpStatusNeverTouchesStatus() {
        List<JdBackfillTarget> targets = List.of(
                liepin(701L, "3001"), liepin(702L, "3002"), liepin(703L, "3003"));
        given(jobMapper.selectJdBackfillBySource("liepin", true, 80, 3)).willReturn(targets);
        // 旧形态：只有文案，没有 diagnostics（老采集端 / 裸异常）
        given(bossApiClient.detailByPlatformId(anyString(), anyString(), any()))
                .willThrow(new IllegalStateException("详情未取到：NOT_FOUND：职位不存在或已下线"));

        JdBackfillResponse response = service.backfillJd(request("liepin", 3));

        assertEquals(3, response.getNotFound());
        assertEquals(0, response.getMarkedOffline());
        assertEquals(0, response.getFailed());
        verify(jobMapper, never()).offlineExpiredBatch(anyList(), any(), anyString());
    }

    // ==================== 4. 反例：防守生效 ====================

    @Test
    @DisplayName("T123-4 对照探测指向已过期岗位：一条都不标记，整批 aborted")
    void deadProbeAbortsWholeBatchWithoutMarkingAnything() {
        List<JdBackfillTarget> targets = List.of(
                liepin(801L, "4001"), liepin(802L, "4002"), liepin(803L, "4003"));
        given(jobMapper.selectJdBackfillBySource("liepin", true, 80, 3)).willReturn(targets);
        given(bossApiClient.detailByPlatformId(anyString(), anyString(), any()))
                .willThrow(expired());
        // 把对照探测压到"每 1 条一次"，并强制指向一个已知过期的 id
        // —— 这正是验收第 3 条要实测的场景，这里先钉成回归
        ReflectionTestUtils.setField(service, "offlineProbeEvery", 1);
        ReflectionTestUtils.setField(service, "offlineProbeJobId", "80508611");

        JdBackfillResponse response = service.backfillJd(request("liepin", 3));

        assertEquals(0, response.getMarkedOffline(), "防守生效时一条都不能标");
        verify(jobMapper, never()).offlineExpiredBatch(anyList(), any(), anyString());
        verify(jobCache, never()).evictOnJobChange();
        // 整批必须 aborted，且 note 说清是"防守拦下的"而不是采集端报错
        assertNotNull(response.getNote());
        assertTrue(response.getNote().contains("防守") || response.getNote().contains("对照"),
                "note 要说清是防守拦下的，实际=" + response.getNote());
        // 候选要按 notFound 记账（它们确实没被下架）
        assertEquals(3, response.getNotFound());
        assertEquals(0, response.getFailed());
    }

    // ==================== 5. 停止规则 ====================

    @Test
    @DisplayName("T123-5 连续 3 条 NOT_FOUND 也不中止：后面的活岗位照补（NOT_FOUND 不算连续失败）")
    void consecutiveNotFoundDoesNotStopTheBatch() {
        Set<String> deadIds = Set.of("5001", "5002", "5003");
        List<JdBackfillTarget> targets = List.of(
                liepin(901L, "5001"), liepin(902L, "5002"), liepin(903L, "5003"),
                liepin(904L, "5004"));
        given(jobMapper.selectJdBackfillBySource("liepin", true, 80, 4)).willReturn(targets);
        given(bossApiClient.detailByPlatformId(anyString(), anyString(), any()))
                .willAnswer(invocation -> {
                    String jobId = invocation.getArgument(1);
                    if (deadIds.contains(jobId)) {
                        throw expired();
                    }
                    return item(JD_TEXT);
                });
        given(jobMapper.backfillJdById(any(), anyString(), anyString(), anyInt())).willReturn(1);
        given(jobMapper.offlineExpiredBatch(anyList(), any(), anyString())).willReturn(3);

        JdBackfillResponse response = service.backfillJd(request("liepin", 4));

        // 第 4 条（活岗位）必须真的被补到 —— 这才是"没被提前掐断"的证据
        assertEquals(1, response.getUpdated());
        assertEquals(4, response.getDetailCalls(), "4 条直取，都没有触发中止");
        assertEquals(3, response.getMarkedOffline());
        assertNull(response.getNote(), "NOT_FOUND 不该触发任何中止");
    }

    // ==================== 6. 挑不出对照 ====================

    @Test
    @DisplayName("T123-6 库里挑不出对照岗位：不标记（没有反证就不动 status）")
    void noProbeCandidateMeansNoMarking() {
        List<JdBackfillTarget> targets = List.of(
                liepin(1001L, "6001"), liepin(1002L, "6002"));
        given(jobMapper.selectJdBackfillBySource("liepin", true, 80, 2)).willReturn(targets);
        given(bossApiClient.detailByPlatformId(anyString(), anyString(), any()))
                .willThrow(expired());
        // 挑不出对照：库里没有"在招 + 有 JD + 有 platform id"的行
        given(jobMapper.selectProbeJob(anyString(), anyInt())).willReturn(null);
        // 压到每 1 条一探，才轮得到"挑对照"这一步
        ReflectionTestUtils.setField(service, "offlineProbeEvery", 1);

        JdBackfillResponse response = service.backfillJd(request("liepin", 2));

        assertEquals(0, response.getMarkedOffline());
        verify(jobMapper, never()).offlineExpiredBatch(anyList(), any(), anyString());
        assertNotNull(response.getNote());
        assertTrue(response.getNote().contains("对照") || response.getNote().contains("防守"),
                "note 要说明是找不到对照岗位，实际=" + response.getNote());
    }

    // ==================== 辅助 ====================

    private static JdBackfillRequest request(String source, int limit) {
        JdBackfillRequest request = new JdBackfillRequest();
        request.setSource(source);
        request.setLimit(limit);
        request.setOnlyMissing(true);
        return request;
    }

    private static JdBackfillTarget liepin(Long id, String sourceJobId) {
        JdBackfillTarget target = new JdBackfillTarget();
        target.setId(id);
        target.setSource("liepin");
        target.setTitle("Java开发工程师");
        target.setCompanyName("测试公司");
        target.setCity("广州黄埔区");
        target.setSourceUrl("https://www.liepin.com/job/" + sourceJobId + ".shtml");
        target.setSourceJobId(sourceJobId);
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
