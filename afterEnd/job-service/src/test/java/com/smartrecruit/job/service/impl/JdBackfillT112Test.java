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
import com.smartrecruit.job.dto.IngestResponse;
import com.smartrecruit.job.dto.JdBackfillRequest;
import com.smartrecruit.job.dto.JdBackfillResponse;
import com.smartrecruit.job.dto.JdBackfillTarget;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.entity.SpiderLog;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import com.smartrecruit.job.mapper.SkillTagMapper;
import com.smartrecruit.job.ingest.IngestGuard;
import com.smartrecruit.job.ingest.IngestGuardResult;
import com.smartrecruit.job.mapper.SpiderLogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * T112 的单元测试：A（判重命中时补 JD）+ B（存量批量回填的三态分支）。
 *
 * <h3>这里测的是"分支与计数"，不是"能不能采集"</h3>
 * 真采集要打 BOSS 详情，每次 15~25s 且消耗账号风控额度 —— 那种验证放到验收里手动跑，
 * 不该进 {@code mvn test}（否则每次构建都在烧额度，CI 上根本跑不了）。
 *
 * <p><b>重点断言</b>：
 * <ol>
 *   <li>A 命中判重且带 JD 时 {@code backfilled=1}，且<b>不插入 job、不写 spider_log</b>
 *       —— 这是"补 JD 不产生新行"的代码级证据；</li>
 *   <li>A 命中判重但不带 JD 时仍按 {@code duplicated} 处理（老语义不变）；</li>
 *   <li>{@code withJd} 只统计新增（T108 口径未改）；</li>
 *   <li>B 里已有 JD 的岗位<b>连采集都不发起</b>（幂等第一道闸）；</li>
 *   <li>B 里没 JD 的走"定位 → 详情"两段，写 1 行、算 {@code updated}。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
class JdBackfillT112Test {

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
    /** 真的登记处：它是纯内存容器，没有外部依赖，用真的才测得到计数口径。 */
    @Spy
    private JdBackfillTaskRegistry taskRegistry = new JdBackfillTaskRegistry();
    /** 间隔器必须 mock —— 否则每个用例真睡 15~25 秒（T113 起详情之间要等）。 */
    @Mock
    private DetailPacer detailPacer;
    /** 用真的 ObjectMapper：rawText 解析是被测代码的一部分，mock 掉就测不到了。 */
    @Spy
    private ObjectMapper objectMapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Mock
    private IngestGuard ingestGuard;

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

    @BeforeEach
    void wireIngestGuard() {
        // T148：ingest() 现在会先过 IngestGuard.filter。单元测试只验 ingest 自身编排，
        // 这里让 filter 原样放行（received=accepted=入参条数），不影响既有分支断言。
        // 用 lenient：本类用例大多只走回填分支、不经过 filter，严格模式会报"多余打桩"。
        lenient().when(ingestGuard.filter(any())).thenAnswer(inv -> {
            List<BossJobItem> list = inv.getArgument(0);
            IngestGuardResult r = new IngestGuardResult();
            int n = (list == null) ? 0 : list.size();
            r.setReceived(n);
            r.setAccepted(n);
            if (list != null) {
                r.getAcceptedItems().addAll(list);
            }
            return r;
        });
    }

    /** 一段"像 JD"的正文：含「岗位职责」且远超 80 字符，能过 isJdLike 两道判定。 */
    private static final String JD_TEXT = "岗位职责：\n1、负责招聘平台后端服务的设计与开发；\n"
            + "2、参与数据采集链路与清洗规则的实现；\n3、配合前端完成接口联调与性能优化。\n"
            + "任职要求：熟悉 Java / Spring Boot / MySQL，有微服务经验者优先。";

    private static final String SOURCE_URL = "https://www.zhipin.com/job_detail/t112unit.html";

    // ==================== A：日常路径 ====================

    @Test
    @DisplayName("A1 判重命中且本次带 JD：只补 JD，backfilled=1，不新增行、不写 spider_log")
    void ingestDuplicateWithJdBackfillsWithoutInserting() {
        IngestRequest request = rawTextRequest("{\"source_url\":\"" + SOURCE_URL + "\","
                + "\"title\":\"Java开发工程师\",\"company\":\"测试公司\",\"city\":\"广州黄埔区\","
                + "\"description\":\"" + JSON_JD + "\"}");

        // 判重命中（库里已有同 URL）
        given(spiderLogMapper.countByUrlHash(anyString())).willReturn(1);
        // 回填真的写了一行
        given(jobMapper.backfillJdBySourceUrl(anyString(), anyString(), anyString(), any(), anyInt()))
                .willReturn(1);
        given(jobMapper.touchSeenBySourceUrls(anyList(), any())).willReturn(1);

        IngestResponse response = service.ingest(request);

        assertEquals(1, response.getBackfilled(), "带 JD 命中去重应记 backfilled=1");
        assertEquals(0, response.getInserted(), "补 JD 不是新增");
        assertEquals(0, response.getDuplicated(), "回填成功的那条不应再算重复");
        assertEquals(0, response.getWithJd(), "withJd 只统计新增（T108 口径未改）");
        assertEquals(0, response.getCount(), "count 与 inserted 同值");

        // 这两条是"补 JD 不产生新行"的硬证据
        verify(jobMapper, never()).insert(any(Job.class));
        verify(spiderLogMapper, never()).insert(any(SpiderLog.class));
    }

    @Test
    @DisplayName("A2 判重命中但本次不带 JD：维持老语义 duplicated=1")
    void ingestDuplicateWithoutJdStaysDuplicated() {
        IngestRequest request = rawTextRequest("{\"source_url\":\"" + SOURCE_URL + "\","
                + "\"title\":\"Java开发工程师\",\"company\":\"测试公司\",\"city\":\"广州黄埔区\"}");

        given(spiderLogMapper.countByUrlHash(anyString())).willReturn(1);

        IngestResponse response = service.ingest(request);

        assertEquals(0, response.getBackfilled());
        assertEquals(1, response.getDuplicated(), "没带 JD 的重复仍按重复跳过");
        verify(jobMapper, never()).backfillJdBySourceUrl(anyString(), anyString(), anyString(), any(), anyInt());
    }

    // ==================== B：存量批量 ====================

    @Test
    @DisplayName("B1 已有 JD 的岗位：skip，且完全不发起采集")
    void backfillSkipsJobsThatAlreadyHaveJd() {
        JdBackfillRequest request = new JdBackfillRequest();
        request.setSource("boss");
        request.setLimit(1);
        // JD_MIN_LENGTH=80：这里给 200，明确"已有的不覆盖"
        given(jobMapper.selectJdBackfillBySource("boss", true, 80, 1))
                .willReturn(List.of(target(64L, 200)));

        JdBackfillResponse response = service.backfillJd(request);

        assertEquals(1, response.getRequested());
        assertEquals(1, response.getSkipped());
        assertEquals(0, response.getUpdated());
        assertEquals(0, response.getFailed());
        assertFalse(response.getDetails().get(0).getOk());
        verifyNoInteractions(bossApiClient);
    }

    @Test
    @DisplayName("B2 没有 JD 的岗位：定位后取详情，写 1 行并计 updated=1")
    void backfillFetchesDetailForJobWithoutJd() {
        JdBackfillRequest request = new JdBackfillRequest();
        request.setJobIds(List.of(64L));
        given(jobMapper.selectJdBackfillByIds(List.of(64L)))
                .willReturn(List.of(target(64L, 0)));

        // 第一段定位：列表里带 JD 没带都行，这里给"不带正文"的形态（BOSS 列表本来就不带）
        BossJobItem located = item(SOURCE_URL, null);
        // 第二段详情：带上正文
        BossJobItem detailed = item(SOURCE_URL, JD_TEXT);
        given(bossApiClient.search(any(IngestRequest.class), eq("boss")))
                .willReturn(List.of(located))
                .willReturn(List.of(detailed));
        given(jobMapper.backfillJdById(eq(64L), anyString(), anyString(), anyInt())).willReturn(1);

        JdBackfillResponse response = service.backfillJd(request);

        assertEquals(1, response.getUpdated());
        assertEquals(0, response.getSkipped());
        assertEquals(0, response.getFailed());
        assertEquals(JD_TEXT.length(), response.getDetails().get(0).getJdLen());
        // 只写 jd 两列，按 id 定位（没有 last_seen_at 参数 —— 这是"不刷 last_seen_at"的证据）
        verify(jobMapper).backfillJdById(eq(64L), eq(JD_TEXT), eq("detail"), eq(80));
    }

    @Test
    @DisplayName("B3 采集端重搜未命中：计 notFound=1（T113 起不算 failed），且不写库")
    void backfillFailsWhenJobNotInSearchResult() {
        JdBackfillRequest request = new JdBackfillRequest();
        request.setJobIds(List.of(64L));
        given(jobMapper.selectJdBackfillByIds(List.of(64L)))
                .willReturn(List.of(target(64L, 0)));
        // 标题、公司名各搜一次都不含目标 URL（公司名从 target 里来，这里也给空结果）
        given(bossApiClient.search(any(IngestRequest.class), eq("boss")))
                .willReturn(List.of(item("https://www.zhipin.com/job_detail/other.html", null)));

        JdBackfillResponse response = service.backfillJd(request);

        assertEquals(0, response.getUpdated());
        // T113：重搜未命中单独计 notFound —— 绝大多数情况是岗位已下架，不是故障。
        // 原来断言的是 failed=1，混在一起会让"失败"这个数字失去报警意义。
        assertEquals(1, response.getNotFound(), "重搜未命中应计入 notFound");
        assertEquals(0, response.getFailed(), "重搜未命中不算 failed");
        verify(jobMapper, never()).backfillJdById(any(), anyString(), anyString(), anyInt());
    }

    // ==================== 构造辅助 ====================

    /** JD 文本内联进 rawText 的 JSON 时必须转义换行，否则 JSON 解析失败。 */
    private static final String JSON_JD = JD_TEXT.replace("\n", "\\n");

    private static IngestRequest rawTextRequest(String jsonArrayItem) {
        IngestRequest request = new IngestRequest();
        request.setRawText("[" + jsonArrayItem + "]");
        request.setSource("boss");
        return request;
    }

    private static JdBackfillTarget target(Long id, int jdLen) {
        JdBackfillTarget target = new JdBackfillTarget();
        target.setId(id);
        target.setSource("boss");
        target.setTitle("Java开发工程师");
        target.setCompanyName("测试公司");
        target.setCity("广州黄埔区");
        target.setSourceUrl(SOURCE_URL);
        target.setJdLen(jdLen);
        return target;
    }

    private static BossJobItem item(String sourceUrl, String jd) {
        BossJobItem item = new BossJobItem();
        // T113：job_id 必须与 URL 一致。以前这里写死 "t112unit"，导致 B3 里那条
        // "other.html" 噪音带着目标的 job_id —— 按 job_id 建索引会把它当成目标命中
        // （T113 的索引就是靠 job_id 的，写死的假 id 会把"未命中"测成"命中"）。
        item.setJobId(JdLocateIndex.extractJobId(sourceUrl));
        item.setTitle("Java开发工程师");
        item.setCompany("测试公司");
        item.setCity("广州");
        item.setSourceUrl(sourceUrl);
        item.setDescription(jd);
        return item;
    }
}
