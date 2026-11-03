package com.smartrecruit.job.service.impl;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.smartrecruit.job.budget.CrawlBudgetService;
import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.client.BossApiClient;
import com.smartrecruit.job.credibility.CredibilityPersistenceService;
import com.smartrecruit.job.dto.BossJobItem;
import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.dto.IngestResponse;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.ingest.IngestGuard;
import com.smartrecruit.job.ingest.IngestGuardResult;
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
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * T163（一）：把 BOSS 的 {@code security_id} <b>存下来</b>。
 *
 * <h3>为什么这组用例必须存在</h3>
 * 本单的核心承诺是"补 JD 不再靠重搜定位"。这个承诺能不能兑现，取决于
 * <b>库里那一列有没有值</b>——而列有没有值，又取决于三个写入点都在不在：
 * <ol>
 *   <li>新增行：{@code convertToJob} 写 {@code securityId}（只有 boss）；</li>
 *   <li>按平台 ID 判重命中：{@code updateSecurityIdIfAbsent} 补写；</li>
 *   <li>按 URL 判重命中：{@code updateSecurityIdBySourceUrl} 补写。</li>
 * </ol>
 * 漏掉 ②③ 的后果是<b>静默的</b>：新采的岗位有值、存量的 519 条永远没有，
 * 而"补 JD"的对象恰恰全是存量 —— 功能看起来上线了，收益一条都没发生。
 *
 * <h3>为什么还要断言"猎聘/智联必须是 NULL"</h3>
 * 采集端的 {@code security_id} 只对 BOSS 有。若代码在没有值的平台上写了个
 * 兜底值（比如拿 {@code source_job_id} 顶上），补 JD 会拿错键去打详情，
 * 结果只是一片 notFound —— 看起来像"岗位都下架了"，实际是键错了。
 */
@ExtendWith(MockitoExtension.class)
class JobIngestSecurityIdT163Test {

    /** T147：回填提交前会先"预占"页数额度；本类不验额度，给个返回 null 的 mock。 */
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
    private IngestGuard ingestGuard;

    @InjectMocks
    private JobIngestServiceImpl service;

    @Mock
    private PlatformScraperRegistry scraperRegistry;

    @BeforeEach
    void wireRegistryAndGuard() {
        PlatformScraperRegistry real = new PlatformScraperRegistry(List.of(
                new BossPlatformScraper(bossApiClient, detailPacer),
                new LiepinPlatformScraper(bossApiClient, detailPacer),
                new ZhilianPlatformScraper(bossApiClient)));
        lenient().when(scraperRegistry.require(any())).thenAnswer(inv ->
                real.require(inv.getArgument(0)));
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

    /**
     * 实测<b>最长</b>的 security_id：332 字符（采集端缓存 270 条里的 max）。
     *
     * <p>用重复串拼而不是抄一串真值：真值来自线上岗位，不该进仓库；
     * 这里要钉的是"长度量级 + 不截断"。332 是实测量出的上限，是列宽争议的起因 ——
     * 它必须能原样落库，而 513 必须被拒绝（见 S9）。
     */
    private static final String SECURITY_ID = "a1B2c3D4e5F6g7H8i9J0".repeat(16) + "a1B2c3D4e5F6";

    // ==================== 1. 新增行 ====================

    @Test
    @DisplayName("S1 boss 新岗位入库：security_id 一起写进去（实测最长 332 字符原样落库）")
    void newBossJobStoresSecurityId() {
        IngestRequest request = request("boss", "https://www.zhipin.com/job_detail/a39bd145e48367160nZ83N65F1VT.html", SECURITY_ID);
        given(jobMapper.selectIdBySourceJobId(anyString(), anyString())).willReturn(null);
        given(spiderLogMapper.countByUrlHash(anyString())).willReturn(0);
        given(jobMapper.insert(any(Job.class))).willReturn(1);
        given(jobMapper.touchSeenBySourceUrls(anyList(), any())).willReturn(0);

        IngestResponse response = service.ingest(request);

        assertEquals(1, response.getInserted());
        ArgumentCaptor<Job> captor = ArgumentCaptor.forClass(Job.class);
        verify(jobMapper).insert(captor.capture());
        Job inserted = captor.getValue();
        assertEquals(SECURITY_ID, inserted.getSecurityId(), "boss 新增行必须带上 security_id");
        assertEquals(332, inserted.getSecurityId().length(),
                "实测最长值必须原样落库（被截成空壳就说明列宽或判空写错了）");
    }

    @Test
    @DisplayName("S9 超过列宽（>512）：写 NULL 并打 WARN，绝不截断成错键")
    void tooLongSecurityIdIsNulledWithWarning() {
        String tooLong = "a1B2c3D4e5F6g7H8i9J0".repeat(26); // 520 字符
        assertEquals(520, tooLong.length());

        Logger logger = (Logger) LoggerFactory.getLogger(JobIngestServiceImpl.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            IngestRequest request = request("boss",
                    "https://www.zhipin.com/job_detail/a39bd145e48367160nZ83N65F1VT.html", tooLong);
            given(jobMapper.selectIdBySourceJobId(anyString(), anyString())).willReturn(null);
            given(spiderLogMapper.countByUrlHash(anyString())).willReturn(0);
            given(jobMapper.insert(any(Job.class))).willReturn(1);
            given(jobMapper.touchSeenBySourceUrls(anyList(), any())).willReturn(0);

            IngestResponse response = service.ingest(request);

            assertEquals(1, response.getInserted(), "超长不该让整条入库失败");

            ArgumentCaptor<Job> captor = ArgumentCaptor.forClass(Job.class);
            verify(jobMapper).insert(captor.capture());
            assertNull(captor.getValue().getSecurityId(),
                    "超长必须写 NULL：截断得到的是'看起来对但错'的键，会把 notFound 口径污染掉");

            assertTrue(appender.list.stream().anyMatch(event ->
                            event.getLevel() == Level.WARN
                                    && event.getFormattedMessage().contains("security_id 超长")
                                    && event.getFormattedMessage().contains("520")),
                    "必须留下可查的 WARN（带长度与 url），否则'这条为什么没有键'无从解释");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    @DisplayName("S2 liepin 新岗位：security_id 必须是 NULL（不得拿 source_job_id 冒充）")
    void newLiepinJobKeepsSecurityIdNull() {
        IngestRequest request = request("liepin", "https://www.liepin.com/job/1985753371.shtml", SECURITY_ID);
        given(jobMapper.selectIdBySourceJobId(anyString(), anyString())).willReturn(null);
        given(spiderLogMapper.countByUrlHash(anyString())).willReturn(0);
        given(jobMapper.insert(any(Job.class))).willReturn(1);
        given(jobMapper.touchSeenBySourceUrls(anyList(), any())).willReturn(0);

        service.ingest(request);

        ArgumentCaptor<Job> captor = ArgumentCaptor.forClass(Job.class);
        verify(jobMapper).insert(captor.capture());
        Job inserted = captor.getValue();
        assertEquals("liepin", inserted.getSource());
        assertNull(inserted.getSecurityId(),
                "猎聘的详情不认 security_id；写任何值进来都会让'直连'全部静默失败");
        assertEquals("1985753371", inserted.getSourceJobId(), "source_job_id 该写还得写，两列互不影响");
    }

    @Test
    @DisplayName("S3 采集端没给 security_id（boss 也可能缺）：写入 NULL，不写空串")
    void missingSecurityIdStaysNull() {
        IngestRequest request = request("boss", "https://www.zhipin.com/job_detail/a39bd145e48367160nZ83N65F1VT.html", null);
        given(jobMapper.selectIdBySourceJobId(anyString(), anyString())).willReturn(null);
        given(spiderLogMapper.countByUrlHash(anyString())).willReturn(0);
        given(jobMapper.insert(any(Job.class))).willReturn(1);
        given(jobMapper.touchSeenBySourceUrls(anyList(), any())).willReturn(0);

        service.ingest(request);

        ArgumentCaptor<Job> captor = ArgumentCaptor.forClass(Job.class);
        verify(jobMapper).insert(captor.capture());
        assertNull(captor.getValue().getSecurityId(),
                "NULL 表示'平台没给'；空串会让统计把它算成'有值'");
    }

    // ==================== 2. 判重命中（存量行） ====================

    @Test
    @DisplayName("S4 按平台 ID 命中：补写 security_id（存量 519 条 boss 行靠这一支才有值）")
    void platformIdHitFillsSecurityId() {
        IngestRequest request = request("boss", "https://www.zhipin.com/job_detail/a39bd145e48367160nZ83N65F1VT.html", SECURITY_ID);
        given(jobMapper.selectIdBySourceJobId(eq("boss"), eq("a39bd145e48367160nZ83N65F1VT"))).willReturn(77L);
        given(jobMapper.touchSeenByIds(anyList(), any())).willReturn(1);
        given(jobMapper.updateSecurityIdIfAbsent(77L, SECURITY_ID)).willReturn(1);

        IngestResponse response = service.ingest(request);

        assertEquals(1, response.getDuplicated(), "命中不插行，仍算重复");
        verify(jobMapper).updateSecurityIdIfAbsent(77L, SECURITY_ID);
        verify(jobMapper, never()).insert(any(Job.class));
    }

    @Test
    @DisplayName("S5 URL hash 命中：按 source_url 补写 security_id（与 T116 的自愈同构）")
    void urlHitFillsSecurityId() {
        String url = "https://www.58.com/job/123456.shtml";
        IngestRequest request = request("boss", url, SECURITY_ID);
        given(spiderLogMapper.countByUrlHash(anyString())).willReturn(1);
        given(jobMapper.touchSeenBySourceUrls(anyList(), any())).willReturn(1);
        given(jobMapper.updateSecurityIdBySourceUrl(url, SECURITY_ID)).willReturn(1);

        service.ingest(request);

        verify(jobMapper).updateSecurityIdBySourceUrl(url, SECURITY_ID);
        verify(jobMapper, never()).updateSecurityIdIfAbsent(any(), anyString());
    }

    @Test
    @DisplayName("S6 命中的是 liepin：一个补写请求都不发（那边没有这个键）")
    void liepinHitDoesNotTouchSecurityId() {
        IngestRequest request = request("liepin", "https://www.liepin.com/job/1985753371.shtml", SECURITY_ID);
        given(jobMapper.selectIdBySourceJobId(anyString(), anyString())).willReturn(88L);
        given(jobMapper.touchSeenByIds(anyList(), any())).willReturn(1);

        service.ingest(request);

        verify(jobMapper, never()).updateSecurityIdIfAbsent(any(), anyString());
        verify(jobMapper, never()).updateSecurityIdBySourceUrl(anyString(), anyString());
    }

    @Test
    @DisplayName("S7 补写 security_id 抛异常：不影响本条判重结论（仍记 duplicated，不记 failed）")
    void fillFailureDoesNotBreakIngest() {
        IngestRequest request = request("boss", "https://www.zhipin.com/job_detail/a39bd145e48367160nZ83N65F1VT.html", SECURITY_ID);
        given(jobMapper.selectIdBySourceJobId(anyString(), anyString())).willReturn(99L);
        given(jobMapper.touchSeenByIds(anyList(), any())).willReturn(1);
        given(jobMapper.updateSecurityIdIfAbsent(eq(99L), anyString()))
                .willThrow(new IllegalStateException("Deadlock found"));

        IngestResponse response = service.ingest(request);

        assertEquals(1, response.getDuplicated());
        assertEquals(0, response.getFailed(), "补写是'顺带变好'，失败不该把这条记成入库失败");
    }

    // ==================== 构造辅助 ====================

    private static IngestRequest request(String source, String sourceUrl, String securityId) {
        String item = "{\"source_url\":\"" + sourceUrl + "\","
                + "\"title\":\"Java开发工程师\",\"company\":\"测试公司\",\"city\":\"广州黄埔区\","
                + "\"source\":\"" + source + "\""
                + (securityId == null ? "" : ",\"security_id\":\"" + securityId + "\"")
                + "}";
        IngestRequest request = new IngestRequest();
        request.setRawText("[" + item + "]");
        request.setSource(source);
        return request;
    }
}
