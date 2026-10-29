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
import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.dto.JdBackfillRequest;
import com.smartrecruit.job.dto.JdBackfillResponse;
import com.smartrecruit.job.dto.JdBackfillSubmitResponse;
import com.smartrecruit.job.dto.JdBackfillTarget;
import com.smartrecruit.job.dto.JdBackfillTaskStatus;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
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
 * T113 的单元测试：<b>批量定位</b>（一页覆盖多条、每批 ≤2 次搜索）+ <b>只给目标打详情</b>
 * + <b>异步受理与轮询</b> + <b>notFound 与 failed 分开计</b>。
 *
 * <h3>这里测的是"编排与计数"，不是"能不能采集"</h3>
 * 真采集要打 BOSS 详情，每条 15~25s 且消耗账号风控额度 —— 那种验证放到验收里手动跑，
 * 不该进 {@code mvn test}（否则每次构建都在烧额度，CI 上根本跑不了）。
 *
 * <h3>关键断言（每一条都对应工单里的一句话）</h3>
 * <ol>
 *   <li><b>5 条目标只搜 2 次</b>（原来 2×N=10 次）—— {@code searchCalls == 2}；</li>
 *   <li><b>只给命中的目标打详情</b> —— 3 条命中就是 {@code detailCalls == 3}、
 *       间隔器恰好被调用 <b>2 次</b>（3 条之间两个空档）。这条断言就是"15s 间隔还在"的证据：</li>
 *   <li><b>URL 带跟踪参数也能命中</b> —— 走 job_id 索引，不是整条 URL 比较；</li>
 *   <li><b>未命中记 notFound</b>，{@code failed == 0}；</li>
 *   <li><b>提交立即返回</b>：采集线程被闩住时 {@code submitBackfillJd} 仍在 500ms 内返回
 *       {@code taskId}，且此时 {@code done == 0}；放开后能轮询到 {@code done}。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
class JdBackfillT113Test {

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
    /** 真的登记处（纯内存容器），用真的才测得到计数口径与任务快照。 */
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

    /** 一段"像 JD"的正文：含「岗位职责」且远超 80 字符，能过 isJdLike 两道判定。 */
    private static final String JD_TEXT = "岗位职责：\n1、负责招聘平台后端服务的设计与开发；\n"
            + "2、参与数据采集链路与清洗规则的实现；\n3、配合前端完成接口联调与性能优化。\n"
            + "任职要求：熟悉 Java / Spring Boot / MySQL，有微服务经验者优先。";

    // ==================== 批量定位 ====================

    @Test
    @DisplayName("T113-1 五条目标：两次搜索覆盖三条 + 只打三次详情 + 两条未找到")
    void batchLocatesOnceAndOnlyFetchesDetailsForTargets() {
        List<JdBackfillTarget> targets = new ArrayList<>();
        // 五条同城同平台：会落进同一个分组（一次编排）
        for (long id = 1; id <= 5; id++) {
            targets.add(target(id, "Java开发工程师", "公司" + id, "长沙岳麓区", url("job" + id)));
        }
        given(jobMapper.selectJdBackfillBySource("boss", true, 80, 5)).willReturn(targets);

        // 标题搜索结果：命中 id=1（第 1 位）、id=3（第 4 位）、id=5（第 8 位）；
        // 故意让 id=3 的那条 URL 带跟踪参数 —— 只能靠 job_id 索引命中。
        List<BossJobItem> page = new ArrayList<>();
        page.add(item(url("job1"), "sid1"));
        page.add(item(url("noise1"), "sidN1"));
        page.add(item(url("noise2"), "sidN2"));
        page.add(item(url("job3") + "?ka=search_list_1", "sid3"));
        page.add(item(url("noise3"), "sidN3"));
        page.add(item(url("noise4"), "sidN4"));
        page.add(item(url("noise5"), "sidN5"));
        page.add(item(url("job5"), "sid5"));
        // 公司名搜索（id=2 / id=4 的目标）：页里没有它们 → 未命中
        List<BossJobItem> pageByCompany = List.of(item(url("noise9"), "sidN9"));

        given(bossApiClient.search(any(IngestRequest.class), eq("boss")))
                .willReturn(page)
                .willReturn(pageByCompany);
        given(bossApiClient.supportsPerIdDetail()).willReturn(true);
        given(bossApiClient.detailBySecurityId(anyString()))
                .willReturn(item(url("detail"), "sid", JD_TEXT));
        given(jobMapper.backfillJdById(any(), anyString(), anyString(), anyInt())).willReturn(1);

        JdBackfillResponse response = service.backfillJd(request());

        // ① 搜索次数：2（标题 1 次 + 公司名 1 次），而目标是 5 条 —— 这就是"总量从 2×N 降到 2"
        assertEquals(2, response.getSearchCalls(), "每批只允许 2 次定位搜索");
        assertEquals(2, response.getSearchedQueries().size());
        verify(bossApiClient, times(2)).search(any(IngestRequest.class), eq("boss"));

        // ② 详情：只给命中的 3 条打，夹在中间的 noise 一条都没打
        assertEquals(3, response.getDetailCalls(), "只给目标打详情");
        verify(bossApiClient, times(3)).detailBySecurityId(anyString());
        // 3 条详情之间恰好 2 个空档 —— 这就是"详情间隔 ≥15s"在代码层成立的证据
        verify(detailPacer, times(2)).pause(anyString());

        // ③ 计数：3 成功 + 2 未找到，没有失败
        assertEquals(5, response.getRequested());
        assertEquals(3, response.getUpdated());
        assertEquals(2, response.getNotFound());
        assertEquals(0, response.getFailed());
        assertEquals(0, response.getSkipped());
        assertEquals("per_id", response.getDetailMode());
    }

    @Test
    @DisplayName("T113-2 采集端无 /api/jobs/detail：退回前缀模式，功能不退（仍能补上）")
    void fallsBackToPrefixModeWhenCollectorLacksDetailEndpoint() {
        given(jobMapper.selectJdBackfillBySource("boss", true, 80, 10))
                .willReturn(List.of(target(64L, "Java开发工程师", "测试公司", "广州黄埔区", url("job64"))));
        given(bossApiClient.supportsPerIdDetail()).willReturn(false);

        // 第一次（定位）不带正文；第二次（详情轮）带正文
        given(bossApiClient.search(any(IngestRequest.class), eq("boss")))
                .willReturn(List.of(item(url("job64"), "sid64")))
                .willReturn(List.of(item(url("job64"), "sid64", JD_TEXT)));
        given(jobMapper.backfillJdById(any(), anyString(), anyString(), anyInt())).willReturn(1);

        JdBackfillRequest request = request();
        request.setLimit(10);
        JdBackfillResponse response = service.backfillJd(request);

        assertEquals(1, response.getUpdated());
        assertEquals("batch_prefix", response.getDetailMode());
        assertEquals(1, response.getDetailCalls(), "目标在第 1 位 → 前缀长度 1");
        verify(bossApiClient, times(0)).detailBySecurityId(anyString());
    }

    // ==================== 异步 ====================

    @Test
    @DisplayName("T113-3 提交立即返回 taskId（不阻塞），轮询能看到 done 递增到 total")
    void submitReturnsImmediatelyAndPollingSeesProgress() throws Exception {
        given(jobMapper.selectJdBackfillByIds(List.of(64L)))
                .willReturn(List.of(target(64L, "Java开发工程师", "测试公司", "广州黄埔区", url("job64"))));

        // 用闩把采集线程卡住：证明 submit 的返回<b>不依赖</b>采集完成
        CountDownLatch gate = new CountDownLatch(1);
        given(bossApiClient.search(any(IngestRequest.class), eq("boss"))).willAnswer(invocation -> {
            gate.await(3, TimeUnit.SECONDS);
            return List.of(item(url("job64"), "sid64"));
        });
        given(bossApiClient.supportsPerIdDetail()).willReturn(true);
        given(bossApiClient.detailBySecurityId(anyString()))
                .willReturn(item(url("detail"), "sid", JD_TEXT));
        given(jobMapper.backfillJdById(any(), anyString(), anyString(), anyInt())).willReturn(1);

        JdBackfillRequest request = new JdBackfillRequest();
        request.setJobIds(List.of(64L));

        long startedAt = System.currentTimeMillis();
        JdBackfillSubmitResponse accepted = service.submitBackfillJd(request);
        long submitCost = System.currentTimeMillis() - startedAt;

        assertNotNull(accepted.getTaskId());
        assertEquals(1, accepted.getTotal());
        assertEquals(JdBackfillTaskStatus.RUNNING, accepted.getStatus());
        assertTrue(submitCost < 500, "提交必须立即返回（实测 " + submitCost + "ms）");
        assertTrue(accepted.getPollUrl().endsWith(accepted.getTaskId()));

        // 采集还没开始/正在等闩：此时进度必须是 running + done=0
        JdBackfillTaskStatus running = service.getBackfillTask(accepted.getTaskId());
        assertEquals(JdBackfillTaskStatus.RUNNING, running.getStatus());
        assertEquals(0, running.getDone());

        gate.countDown();
        JdBackfillTaskStatus done = awaitDone(accepted.getTaskId(), 5000);
        assertEquals(JdBackfillTaskStatus.DONE, done.getStatus());
        assertEquals(1, done.getDone());
        assertEquals(1, done.getUpdated());
        assertEquals(1, done.getItems().size());
        // 恒等式：done == updated + skipped + notFound + failed
        assertEquals(done.getDone(), done.getUpdated() + done.getSkipped()
                + done.getNotFound() + done.getFailed());

        // T114：这条确实走了 /api/jobs/detail，明细的模式必须是 per_id
        // （工单里写的是 direct，后端实际值是 per_id，前端负责映射成「单条直取」）
        assertEquals("per_id", done.getItems().get(0).getDetailMode());
        assertNotNull(done.getItems().get(0).getElapsedMs());
    }

    @Test
    @DisplayName("T113-4 已有 JD 的岗位：异步路径也一条都不采集，直接 skipped")
    void asyncSkipsJobsWithExistingJd() throws Exception {
        given(jobMapper.selectJdBackfillByIds(List.of(30L, 31L)))
                .willReturn(List.of(target(30L, "t", "c", "长沙岳麓区", url("job30"), 249),
                        target(31L, "t", "c", "长沙岳麓区", url("job31"), 612)));

        JdBackfillRequest request = new JdBackfillRequest();
        request.setJobIds(List.of(30L, 31L));
        JdBackfillSubmitResponse accepted = service.submitBackfillJd(request);

        JdBackfillTaskStatus done = awaitDone(accepted.getTaskId(), 3000);
        assertEquals(2, done.getSkipped());
        assertEquals(0, done.getUpdated());
        assertEquals(0, done.getNotFound());
        assertEquals(0, done.getFailed());
        // 幂等第二道证据：连采集端都没碰
        verifyNoInteractions(bossApiClient);

        // ── T114：逐条明细必须带模式与耗时 ──────────────────────────
        // skipped 是在第一道闸（纯内存判断）里记的，压根没进详情阶段，
        // 所以它的 detailMode 必须是 none —— 把批次的 per_id 贴上来就是错的。
        for (JdBackfillResponse.Detail d : done.getItems()) {
            assertEquals("none", d.getDetailMode(),
                    "skipped 的条目不该被标成用了详情");
            assertNotNull(d.getElapsedMs(), "每条都要有耗时，null 会让前端显示成 —");
            assertTrue(d.getElapsedMs() >= 0, "耗时不能为负");
        }
    }

    @Test
    @DisplayName("T113-5 未知 taskId：返回 null（由 Controller 翻成 404），不伪造空进度")
    void unknownTaskReturnsNull() {
        assertEquals(null, service.getBackfillTask("nope"));
    }

    // ==================== 辅助 ====================

    private JdBackfillTaskStatus awaitDone(String taskId, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        JdBackfillTaskStatus status;
        do {
            status = service.getBackfillTask(taskId);
            if (status != null && !JdBackfillTaskStatus.RUNNING.equals(status.getStatus())) {
                return status;
            }
            Thread.sleep(20);
        } while (System.currentTimeMillis() < deadline);
        fail("任务在 " + timeoutMs + "ms 内没跑完");
        return null;
    }

    private static JdBackfillRequest request() {
        JdBackfillRequest request = new JdBackfillRequest();
        request.setSource("boss");
        request.setLimit(5);
        request.setOnlyMissing(true);
        return request;
    }

    private static String url(String jobId) {
        return "https://www.zhipin.com/job_detail/" + jobId + ".html";
    }

    private static JdBackfillTarget target(Long id, String title, String company, String city, String sourceUrl) {
        return target(id, title, company, city, sourceUrl, 0);
    }

    private static JdBackfillTarget target(Long id, String title, String company, String city,
                                           String sourceUrl, int jdLen) {
        JdBackfillTarget target = new JdBackfillTarget();
        target.setId(id);
        target.setSource("boss");
        target.setTitle(title);
        target.setCompanyName(company);
        target.setCity(city);
        target.setSourceUrl(sourceUrl);
        target.setJdLen(jdLen);
        return target;
    }

    private static BossJobItem item(String sourceUrl, String securityId) {
        return item(sourceUrl, securityId, null);
    }

    private static BossJobItem item(String sourceUrl, String securityId, String jd) {
        BossJobItem item = new BossJobItem();
        item.setSourceUrl(sourceUrl);
        item.setSecurityId(securityId);
        item.setTitle("Java开发工程师");
        item.setCompany("测试公司");
        item.setCity("广州");
        item.setDescription(jd);
        // jobId 由采集端从 URL 抠出来给；这里按同一规则回填，才能测到 job_id 索引
        item.setJobId(JdLocateIndex.extractJobId(sourceUrl));
        return item;
    }
}
