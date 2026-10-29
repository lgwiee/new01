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
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.entity.SpiderLog;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import com.smartrecruit.job.mapper.SkillTagMapper;
import com.smartrecruit.job.mapper.SpiderLogMapper;
import com.smartrecruit.job.ingest.IngestGuard;
import com.smartrecruit.job.ingest.IngestGuardResult;
import com.smartrecruit.job.util.SourceJobIdExtractor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * T116 的单元测试：判重键从 {@code md5(source_url)} 换成 {@code (source, 平台岗位ID)}。
 *
 * <h3>为什么必须有这组用例</h3>
 * T116 要修的是"同一个岗位换 URL 回来会被当成新岗位再插一条"。
 * 真验它需要跑一次真实采集（{@code count=15}），而那会消耗 BOSS 账号的风控额度
 * 并且必须重启服务才生效 —— 都不该放进 {@code mvn test}。
 * 所以这里测的是<b>分支与写库参数</b>：
 * <ul>
 *   <li>平台 ID 命中时 <b>不插行</b>、不写 spider_log；</li>
 *   <li>平台 ID 命中时补 JD 用的是<b>按 id</b> 的方法（按 url 定位会更新 0 行）；</li>
 *   <li>平台 ID 命中时按 id 刷 last_seen_at（漏了就会把在招岗位 7 天后误下架）；</li>
 *   <li>抽不出 ID 时退回 URL hash 判重（老逻辑不能丢）；</li>
 *   <li>URL 命中但库里那行 ID 是空时，把 ID 补进去（自愈）。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class JobIngestT116Test {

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
    @Spy
    private JdBackfillTaskRegistry taskRegistry = new JdBackfillTaskRegistry();
    @Mock
    private DetailPacer detailPacer;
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
        // 用 lenient：本类有些用例只走回填分支、根本不经过 filter，严格模式会报多余打桩。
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

    private static final String JD_TEXT = "岗位职责：\n1、负责招聘平台后端服务的设计与开发；\n"
            + "2、参与数据采集链路与清洗规则的实现；\n3、配合前端完成接口联调与性能优化。\n"
            + "任职要求：熟悉 Java / Spring Boot / MySQL，有微服务经验者优先。";

    private static final String JSON_JD = JD_TEXT.replace("\n", "\\n");

    // ==================== 1. 抽取器 ====================

    @Test
    @DisplayName("E1 BOSS：带查询串/下划线/短横线/波浪号都能抽出同一个 ID")
    void extractZhipinIds() {
        // ?ka=search_list_1 是 T116 的原始动机：同一个岗位，搜索页 URL 带渠道参数
        assertEquals("a39bd145e48367160nZ83N65F1VT", SourceJobIdExtractor.extract(
                "https://www.zhipin.com/job_detail/a39bd145e48367160nZ83N65F1VT.html?ka=search_list_1"));
        assertEquals("3dc16accf051334203N_39-5FVtW", SourceJobIdExtractor.extract(
                "https://www.zhipin.com/job_detail/3dc16accf051334203N_39-5FVtW.html"));
        assertEquals("8c64f66ff35537861XR529S7FFU~", SourceJobIdExtractor.extract(
                "https://www.zhipin.com/job_detail/8c64f66ff35537861XR529S7FFU~.html"));
    }

    @Test
    @DisplayName("E2 猎聘/智联：两种猎聘路径都取数字 ID；智联取整段 CC..J..")
    void extractLiepinAndZhilianIds() {
        assertEquals("1985753371", SourceJobIdExtractor.extract(
                "https://www.liepin.com/job/1985753371.shtml"));
        assertEquals("80549909", SourceJobIdExtractor.extract(
                "https://www.liepin.com/a/80549909.shtml?from=search"));
        assertEquals("CC462765780J40883164313", SourceJobIdExtractor.extract(
                "http://jobs.zhaopin.com/CC462765780J40883164313.htm"));
    }

    @Test
    @DisplayName("E3 抽不出就返回 null（绝不拿整条 URL 或通用页面名冒充 ID）")
    void extractReturnsNullWhenUnrecognized() {
        assertNull(SourceJobIdExtractor.extract(null));
        assertNull(SourceJobIdExtractor.extract("  "));
        // 通用页面名：若被当成 ID，一堆不同岗位会共享 "index" 被判成同一个
        assertNull(SourceJobIdExtractor.extract("https://www.zhipin.com/job_detail/index.html"));
        // 未适配的来源
        assertNull(SourceJobIdExtractor.extract("https://www.58.com/job/123456.shtml"));
        // 智联的非岗位页（企业页），形状不符
        assertNull(SourceJobIdExtractor.extract("https://jobs.zhaopin.com/company/abc.htm"));
    }

    // ==================== 2. 入库判重 ====================

    @Test
    @DisplayName("I1 同岗位换 URL（带 ?ka=）再采：按平台 ID 命中，不插行、不写 spider_log")
    void ingestSamePlatformIdWithNewUrlIsDuplicate() {
        String variantUrl = "https://www.zhipin.com/job_detail/a39bd145e48367160nZ83N65F1VT.html?ka=search_list_1";
        IngestRequest request = request(variantUrl, null);

        // 库里已有这个平台 ID 的行（id=7），但它的 source_url 是"老 URL"
        given(jobMapper.selectIdBySourceJobId(eq("boss"), eq("a39bd145e48367160nZ83N65F1VT")))
                .willReturn(7L);
        given(jobMapper.touchSeenByIds(anyList(), any())).willReturn(1);

        IngestResponse response = service.ingest(request);

        assertEquals(0, response.getInserted(), "同平台 ID 不得插入新行");
        assertEquals(1, response.getDuplicated(), "应判为重复");
        assertEquals(0, response.getBackfilled());
        verify(jobMapper, never()).insert(any(Job.class));
        verify(spiderLogMapper, never()).insert(any(SpiderLog.class));
        // last_seen_at 必须按 id 刷：本批给的 URL 与库里那行不同，按 URL 刷不到
        verify(jobMapper).touchSeenByIds(eq(List.of(7L)), any());
    }

    @Test
    @DisplayName("I2 平台 ID 命中且本次带 JD：按 id 补 JD，记 backfilled，不新增行")
    void ingestSamePlatformIdBackfillsJdById() {
        String variantUrl = "https://www.zhipin.com/job_detail/a39bd145e48367160nZ83N65F1VT.html?ka=search_list_1";
        IngestRequest request = request(variantUrl, JSON_JD);

        given(jobMapper.selectIdBySourceJobId(anyString(), anyString())).willReturn(7L);
        given(jobMapper.backfillJdById(eq(7L), anyString(), anyString(), anyInt())).willReturn(1);
        given(jobMapper.touchSeenByIds(anyList(), any())).willReturn(1);

        IngestResponse response = service.ingest(request);

        assertEquals(1, response.getBackfilled(), "带 JD 命中去重应记 backfilled=1");
        assertEquals(0, response.getDuplicated());
        assertEquals(0, response.getInserted());
        // 关键：必须按 id 补，按 url 补会因为 URL 不同而更新 0 行（静默补不上）
        verify(jobMapper).backfillJdById(eq(7L), eq(JD_TEXT), eq("detail"), eq(80));
        verify(jobMapper, never()).backfillJdBySourceUrl(anyString(), anyString(), anyString(), any(), anyInt());
    }

    @Test
    @DisplayName("I3 抽不出平台 ID：退回 URL hash 判重（老逻辑不能丢）")
    void ingestFallsBackToUrlHashWhenIdMissing() {
        IngestRequest request = request("https://www.58.com/job/123456.shtml", null);

        given(spiderLogMapper.countByUrlHash(anyString())).willReturn(1);
        given(jobMapper.touchSeenBySourceUrls(anyList(), any())).willReturn(1);

        IngestResponse response = service.ingest(request);

        assertEquals(1, response.getDuplicated());
        assertEquals(0, response.getInserted());
        verify(jobMapper, never()).selectIdBySourceJobId(anyString(), anyString());
        verify(jobMapper, never()).insert(any(Job.class));
    }

    @Test
    @DisplayName("I4 URL 命中但库里 ID 为空：把 ID 补进去（自愈），下次走平台 ID 判重")
    void ingestSelfHealsSourceJobIdOnUrlHit() {
        String url = "https://www.zhipin.com/job_detail/a39bd145e48367160nZ83N65F1VT.html";
        IngestRequest request = request(url, null);

        // 按平台 ID 查不到（老行 source_job_id 还是 NULL）
        given(jobMapper.selectIdBySourceJobId(anyString(), anyString())).willReturn(null);
        // 但 URL 命中
        given(spiderLogMapper.countByUrlHash(anyString())).willReturn(1);
        given(jobMapper.touchSeenBySourceUrls(anyList(), any())).willReturn(1);

        IngestResponse response = service.ingest(request);

        assertEquals(1, response.getDuplicated());
        verify(jobMapper).updateSourceJobIdBySourceUrl(url, "a39bd145e48367160nZ83N65F1VT");
    }

    @Test
    @DisplayName("I5 真新岗位：插入时把 source_job_id 一起写进去")
    void ingestNewJobWritesSourceJobId() {
        String url = "https://www.liepin.com/job/1985753371.shtml?from=search";
        // source 必须跟着请求给 liepin：写库与判重用的 source 都取自请求/item，
        // **不**从 URL 反推（T23 定的优先级，T116 不改）。所以这条用例里给 boss 就会
        // 写成 boss、按 (boss, 1985753371) 查重 —— 文件名是 liepin 并不影响这个判断。
        IngestRequest request = request(url, null, "liepin");

        given(jobMapper.selectIdBySourceJobId(anyString(), anyString())).willReturn(null);
        given(spiderLogMapper.countByUrlHash(anyString())).willReturn(0);
        given(jobMapper.insert(any(Job.class))).willReturn(1);
        given(jobMapper.touchSeenBySourceUrls(anyList(), any())).willReturn(0);

        IngestResponse response = service.ingest(request);

        assertEquals(1, response.getInserted());
        ArgumentCaptor<Job> captor = ArgumentCaptor.forClass(Job.class);
        verify(jobMapper).insert(captor.capture());
        Job inserted = captor.getValue();
        assertEquals("1985753371", inserted.getSourceJobId(), "新增行必须带上平台岗位 ID");
        assertEquals("liepin", inserted.getSource());
        // 判重用的 source 与写库用的 source 必须是同一个值
        verify(jobMapper).selectIdBySourceJobId("liepin", "1985753371");
    }

    @Test
    @DisplayName("I6 查重返回 0（而非 null）：不得当成命中，必须继续走 URL 兜底")
    void ingestTreatsZeroHitAsMiss() {
        // MyBatis 查不到给 null，但"用 0 表示没查到"的写法现实中存在（IFNULL 包装、
        // 部分 ORM、以及 Mockito 对 Long 的默认返回值）。若把 0 当命中：这条岗位
        // 既不插入、也不写 spider_log，等于被静默吞掉 —— 而且不报错。
        String url = "https://www.zhipin.com/job_detail/a39bd145e48367160nZ83N65F1VT.html";
        IngestRequest request = request(url, null);

        given(jobMapper.selectIdBySourceJobId(anyString(), anyString())).willReturn(0L);
        given(spiderLogMapper.countByUrlHash(anyString())).willReturn(0);
        given(jobMapper.insert(any(Job.class))).willReturn(1);
        given(jobMapper.touchSeenBySourceUrls(anyList(), any())).willReturn(0);

        IngestResponse response = service.ingest(request);

        assertEquals(1, response.getInserted(), "0 不是命中的行 id，这条应作为新岗位入库");
        assertEquals(0, response.getDuplicated());
        // 也不许拿 id=0 去补 JD / 刷 last_seen_at
        verify(jobMapper, never()).backfillJdById(any(), anyString(), anyString(), anyInt());
        verify(jobMapper, never()).touchSeenByIds(anyList(), any());
    }

    // ==================== 构造辅助 ====================

    private static IngestRequest request(String sourceUrl, String jsonJd) {
        return request(sourceUrl, jsonJd, "boss");
    }

    private static IngestRequest request(String sourceUrl, String jsonJd, String source) {
        String item = "{\"source_url\":\"" + sourceUrl + "\","
                + "\"title\":\"Java开发工程师\",\"company\":\"测试公司\",\"city\":\"广州黄埔区\""
                + (jsonJd == null ? "" : ",\"description\":\"" + jsonJd + "\"")
                + "}";
        IngestRequest request = new IngestRequest();
        request.setRawText("[" + item + "]");
        request.setSource(source);
        return request;
    }

    @Test
    @DisplayName("E4 抽取器对大小写不敏感（与回填 SQL 的 (?i) 对齐）")
    void extractorIsCaseInsensitive() {
        assertEquals("abcdefgh12345678", SourceJobIdExtractor.extract(
                "HTTPS://WWW.ZHIPIN.COM/job_detail/abcdefgh12345678.HTML"));
        assertTrue(SourceJobIdExtractor.extract("https://WWW.LIEPIN.COM/A/80549909.SHTML")
                .startsWith("80549909"));
    }
}
