package com.smartrecruit.job.service.impl;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.job.budget.CrawlBudgetService;
import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.client.BossApiClient;
import com.smartrecruit.job.service.impl.DetailPacer;
import com.smartrecruit.job.credibility.CredibilityPersistenceService;
import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.dto.IngestResponse;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.ingest.IngestGuard;
import com.smartrecruit.job.ingest.IngestGuardResult;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import com.smartrecruit.job.mapper.SkillTagMapper;
import com.smartrecruit.job.mapper.SpiderLogMapper;
import com.smartrecruit.job.platform.PlatformJobItem;
import com.smartrecruit.job.platform.PlatformScraper;
import com.smartrecruit.job.platform.PlatformScraperRegistry;
import com.smartrecruit.job.platform.SearchCommand;
import com.smartrecruit.job.platform.SearchResult;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;

/**
 * T158 ③ 的接线验收：采集端那句 {@code pagination.detail} 要一路走到
 * {@code POST /api/job/ingest} 的响应里，且{@code 重复岗位补 JD} 仍按 {@code backfilled} 记账。
 *
 * <h3>为什么这条必须是"接线"级的用例</h3>
 * T158 之前 {@code pagination.detail} 只解析到 DTO 就没人读了（T157 留下的坑）。
 * 这类"解析对了、但没人往下传"的缺陷，纯函数单测完全抓不到 ——
 * 必须让真实的 {@code ingest()} 跑一遍，再断言返回值上的四个字段。
 *
 * <p>不碰网络、不碰数据库：采集端换成返回固定 {@link SearchResult} 的假适配器，
 * Mapper 全 mock。
 */
@ExtendWith(MockitoExtension.class)
class JobIngestDetailMetaT158Test {

    /**
     * ⚠️ 长度必须 ≥ {@code JD_MIN_LENGTH}(80)：低于下界的正文<b>不算有 JD</b>，
     * 回填路径会直接判 false（这条曾经让本用例误红一次 —— 正文写得像 JD、但只有 62 个字符）。
     */
    private static final String JD_TEXT = "岗位职责：\n"
            + "1、负责招聘平台后端服务的设计与开发，参与需求评审与技术方案落地；\n"
            + "2、参与数据采集链路与清洗规则的实现，保证每日增量数据的完整性；\n"
            + "3、配合前端完成接口联调与性能优化，持续跟进线上问题。\n"
            + "任职要求：熟悉 Java / Spring Boot / MySQL，有微服务与消息队列经验者优先。";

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
    @Mock
    private IngestGuard ingestGuard;
    @Mock
    private PlatformScraperRegistry scraperRegistry;
    @Mock
    private PlatformScraper scraper;
    @Spy
    private ObjectMapper objectMapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @InjectMocks
    private JobIngestServiceImpl service;

    @BeforeEach
    void passThroughGuard() {
        lenient().when(ingestGuard.filter(any())).thenAnswer(inv -> {
            List<com.smartrecruit.job.dto.BossJobItem> list = inv.getArgument(0);
            IngestGuardResult r = new IngestGuardResult();
            int n = list == null ? 0 : list.size();
            r.setReceived(n);
            r.setAccepted(n);
            if (list != null) {
                r.getAcceptedItems().addAll(list);
            }
            return r;
        });
        lenient().when(scraper.platform()).thenReturn("boss");
        lenient().when(scraperRegistry.require(any())).thenReturn(scraper);
    }

    @Test
    @DisplayName("③ 采集端 attempted=5/ok=3 + aborted + 首个 jd_error：四个字段都要出现在 IngestResponse 里")
    void detailMetaReachesIngestResponse() {
        SearchResult.DetailMeta meta = new SearchResult.DetailMeta(
                true, 5, 3, 2, "第 4 条详情返回 37（限流/风控/掉登录），已立即停止。", "37");
        lenient().when(scraper.search(any(SearchCommand.class))).thenReturn(
                new SearchResult("boss", List.of(), 1, false,
                        SearchResult.StopReason.DETAIL_ABORTED, meta));

        IngestResponse response = service.ingest(queryRequest());

        assertEquals(5, response.getDetailAttempted(), "attempted 必须原样透出（admin 按它结算详情额度）");
        assertEquals(2, response.getDetailFailed(), "failed 必须原样透出");
        assertEquals("第 4 条详情返回 37（限流/风控/掉登录），已立即停止。", response.getAborted(),
                "aborted 是安全阀原文，不能被吞成 null（T154/T157 的教训）");
        assertEquals("37", response.getFirstJdError(), "单条症状也要带上，供 error_message 使用");
    }

    @Test
    @DisplayName("③ 没开带 JD（EMPTY）：四个字段是 0/0/null/null，老调用方读到的口径不变")
    void emptyMetaKeepsLegacyShape() {
        lenient().when(scraper.search(any(SearchCommand.class))).thenReturn(
                new SearchResult("boss", List.of(), 1, false, SearchResult.StopReason.EMPTY_PAGE));

        IngestResponse response = service.ingest(queryRequest());

        assertEquals(0, response.getDetailAttempted());
        assertEquals(0, response.getDetailFailed());
        assertNull(response.getAborted());
        assertNull(response.getFirstJdError());
    }

    @Test
    @DisplayName("④ 重复岗位（判重命中）+ 本次带 JD：仍按 backfilled 记账，不混进 inserted")
    void duplicateWithJdStillCountsBackfilled() {
        lenient().when(scraper.search(any(SearchCommand.class))).thenReturn(
                new SearchResult("boss", itemsWithJd(), 1, false, SearchResult.StopReason.SHORT_PAGE));
        // 命中库里的行（id=7），且那一行还没有 JD → UPDATE 影响 1 行
        lenient().when(jobMapper.selectIdBySourceJobId(anyString(), anyString())).thenReturn(7L);
        lenient().when(jobMapper.backfillJdById(eq(7L), anyString(), anyString(), anyInt())).thenReturn(1);
        lenient().when(jobMapper.touchSeenByIds(anyList(), any())).thenReturn(1);

        IngestResponse response = service.ingest(queryRequest());

        assertEquals(0, response.getInserted(), "重复岗位不许产生新行");
        assertEquals(1, response.getBackfilled(), "补上 JD 的重复岗位记 backfilled（T112 口径）");
        assertEquals(0, response.getWithJd(), "withJd 只统计新增行，不许被回填条数污染");
    }

    // ==================== 夹具 ====================

    private IngestRequest queryRequest() {
        IngestRequest request = new IngestRequest();
        request.setQuery("Python");
        request.setCity("长沙");
        request.setPages(1);
        request.setCount(1);
        request.setPlatform("boss");
        return request;
    }

    /** 一条带 JD 的列表项（description ≥ 80 且含「岗位职责」→ 认得出是正文）。 */
    private List<PlatformJobItem> itemsWithJd() {
        PlatformJobItem item = new PlatformJobItem();
        item.setSourceJobId("a39bd145e48367160nZ83N65F1VT");
        item.setTitle("Python 开发工程师");
        item.setCompanyName("某公司");
        item.setCity("长沙");
        // 用真实形状的 URL：抽得出平台岗位 ID，才会走"按 id 回填"那条分支
        item.setSourceUrl("https://www.zhipin.com/job_detail/a39bd145e48367160nZ83N65F1VT.html");
        item.setSource("boss");
        item.setJdText(JD_TEXT);
        List<PlatformJobItem> list = new ArrayList<>();
        list.add(item);
        return list;
    }
}
