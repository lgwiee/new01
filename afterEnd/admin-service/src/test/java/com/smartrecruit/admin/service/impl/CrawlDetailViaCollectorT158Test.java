package com.smartrecruit.admin.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.admin.client.CollectorClient;
import com.smartrecruit.admin.client.JobFeignClient;
import com.smartrecruit.admin.config.CrawlTimingProperties;
import com.smartrecruit.admin.dto.CrawlStartRequest;
import com.smartrecruit.admin.entity.CrawlTask;
import com.smartrecruit.admin.mapper.CrawlTaskMapper;
import com.smartrecruit.common.result.Result;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T158 的接线验收：开关打开后，采集必须走「一次请求补完本页详情」那条路，
 * 且<b>详情额度按 {@code pagination.detail.attempted} 结算</b>。
 *
 * <h3>为什么额度这一条必须单独验</h3>
 * 改造前每条详情前都有一个 {@code usage.detailPages++}（{@code CrawlTaskServiceImpl#enrichAndIngest}）。
 * 改成批量之后 Java 侧只发 1 次 HTTP，<b>那个计数器再也不会被执行</b> ——
 * 如果不动它，任务会按 0 页结算、白花掉的详情额度不被承认（账本比真实访问少记），
 * 而这种少记在页面上完全看不出来（"剩余额度"比实际多一点）。
 * 所以这里断言封装层收到的 {@code detailPagesUsed} 等于 attempted，而不是 0。
 *
 * <p>不碰网络、不碰数据库：CollectorClient 是假的、Mapper 是 mock。
 */
class CrawlDetailViaCollectorT158Test {

    private static final int TARGET = 5;
    /** 采集端真实回包形状：5 条尝试、4 条成功、1 条失败。 */
    private static final int ATTEMPTED = 5;
    private static final int FAILED = 1;
    private static final String ABORT_TEXT = "第 3 条详情返回 37（限流/风控/掉登录），已立即停止。";

    private CrawlTaskMapper mapper;
    private CollectorClient collector;
    private JobFeignClient feign;
    private CrawlTaskServiceImpl service;

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, CrawlTask.class);
    }

    @BeforeEach
    void setUp() throws Exception {
        mapper = mock(CrawlTaskMapper.class);
        collector = mock(CollectorClient.class);
        feign = mock(JobFeignClient.class);

        lenientReserve();
        service = new CrawlTaskServiceImpl(mapper, collector, feign, new ObjectMapper(),
                new CrawlTimingProperties(180, 1, 1, 5));
        setField(service, "detailViaBridgeEnabled", true);
        setField(service, "detailViaCollectorEnabled", true);
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    @Test
    @DisplayName("开关开：searchPage 带 with_detail，整页只入库一次，额度按 attempted=5 结算（不是 0）")
    void batchPathChargesAttempted() throws Exception {
        stubTask();
        when(collector.searchPage(anyString(), any(), eq(1), eq("zhipin"), anyInt(), eq(true)))
                .thenReturn(new CollectorClient.PageResult(items(TARGET, null), detail(ATTEMPTED, FAILED)));
        when(feign.ingest(any(), any())).thenReturn(ingestOk(4, 4, 2));

        service.start(request(true), "Bearer test-token");

        verify(mapper, timeout(30_000).atLeastOnce()).update(any(), any());
        // 一次采集 = 一次 searchPage（不再是 1 + N 次 detail）
        verify(collector, times(1)).searchPage(anyString(), any(), anyInt(), anyString(), anyInt(), eq(true));
        verify(collector, never()).fetchDetail(anyString());
        verify(feign, times(1)).ingest(any(), any());

        Map<String, Object> budget = waitForBudgetBody();
        assertNotNull(budget, "没抓到额度结算请求，用例失效");
        assertEquals(ATTEMPTED, budget.get("detailPagesUsed"),
                "批量路径没有『逐条 +1』的计数点了，必须按采集端 attempted 结算；"
                        + "否则会记成 0（额度账比真实访问少记）");

        Map<String, Object> written = columns(waitForFinishWrapper());
        assertEquals(CrawlTask.STATUS_SUCCESS, written.get("status"),
                "attempted=5/failed=1 且新增带 JD 4 条 → 任务成功（不完整而已，不是失败）");
    }

    @Test
    @DisplayName("开关开 + 安全阀（aborted 非空）：只发 1 次请求、不再翻页，原因写进 error_message")
    void abortValveStopsPagination() throws Exception {
        stubTask();
        when(collector.searchPage(anyString(), any(), anyInt(), anyString(), anyInt(), eq(true)))
                .thenReturn(new CollectorClient.PageResult(items(TARGET, "37"),
                        detail(3, 3, ABORT_TEXT)));   // attempted=3, failed=3 → 全失败 + 安全阀
        when(feign.ingest(any(), any())).thenReturn(ingestOk(0, 5, 0));

        service.start(request(true), "Bearer test-token");

        verify(mapper, timeout(30_000).atLeastOnce()).update(any(), any());
        verify(collector, times(1)).searchPage(anyString(), any(), anyInt(), anyString(), anyInt(), eq(true));

        Map<String, Object> written = columns(waitForFinishWrapper());
        // 岗位入库了算「成功」，但原因绝不能吞（T154 的口径）
        assertEquals(CrawlTask.STATUS_SUCCESS, written.get("status"));
        String note = String.valueOf(written.get("error_message"));
        assertTrue(note.contains(ABORT_TEXT), "采集端安全阀原文必须出现在备注里，实际=" + note);
        assertTrue(note.contains("attempted=3"), "条数要写实话（不是 5，也不是 15），实际=" + note);
    }

    @Test
    @DisplayName("开关开 + 整页都是重复岗位但补到了 JD：不许判成「失败」（T158 修正）")
    void allDuplicatesWithBackfilledIsNotFailure() throws Exception {
        stubTask();
        when(collector.searchPage(anyString(), any(), eq(1), eq("zhipin"), anyInt(), eq(true)))
                .thenReturn(new CollectorClient.PageResult(items(TARGET, null), detail(ATTEMPTED, FAILED)));
        // inserted=0 / withJd=0（新增为 0），但 4 条老岗位补上了 JD
        when(feign.ingest(any(), any())).thenReturn(ingestOk(0, 0, 4));

        service.start(request(true), "Bearer test-token");

        verify(mapper, timeout(30_000).atLeastOnce()).update(any(), any());
        Map<String, Object> written = columns(waitForFinishWrapper());
        assertEquals(CrawlTask.STATUS_SUCCESS, written.get("status"),
                "withJd=0 但 backfilled=4 → 这次任务<b>确实</b>把 JD 补进去了，判失败就是与事实相反");
        String note = String.valueOf(written.get("error_message"));
        assertTrue(note.contains("不完整"), "应写成『不完整』而不是『失败』，实际=" + note);
        assertTrue(note.contains("老岗位补 JD 4 条"), "补了几条也要写出来，实际=" + note);
    }

    @Test
    @DisplayName("开关关（默认）：仍然逐条打详情，searchPage 不带 with_detail（与 T115 逐字一致）")
    void switchOffKeepsPerItemPath() throws Exception {
        CrawlTaskServiceImpl legacy = new CrawlTaskServiceImpl(mapper, collector, feign,
                new ObjectMapper(), new CrawlTimingProperties(180, 1, 1, 5));
        setField(legacy, "detailViaBridgeEnabled", true);
        setField(legacy, "detailViaCollectorEnabled", false);
        try {
            stubTask();
            when(collector.searchPage(anyString(), any(), eq(1), eq("zhipin"), anyInt(), eq(false)))
                    .thenReturn(new CollectorClient.PageResult(items(2, null), null));
            when(collector.fetchDetail(anyString())).thenReturn(CollectorClient.DetailResult.ok("正文".repeat(50)));
            when(feign.ingest(any(), any())).thenReturn(ingestOk(2, 2, 0));

            legacy.start(request(true), "Bearer test-token");

            verify(mapper, timeout(30_000).atLeastOnce()).update(any(), any());
            verify(collector, times(2)).fetchDetail(anyString());
            verify(collector, never()).searchPage(anyString(), any(), anyInt(), anyString(), anyInt(), eq(true));
        } finally {
            legacy.shutdown();
        }
    }

    @Test
    @DisplayName("批量补详情的读超时：5 条 335s（实测 208s），不是逐条公式的 210s")
    void batchDetailTimeoutCoversMeasuredWallClock() {
        CrawlTimingProperties timing = new CrawlTimingProperties(180, 15, 25, 5);
        assertEquals(335, timing.batchDetailReadTimeoutSeconds(5),
                "60 + 5×(25+30)：实测 5 条批量 208s，210s 只有 2s 余量，等于没有余量");
        assertEquals(280, timing.batchDetailReadTimeoutSeconds(4), "60 + 4×55");
        assertEquals(900, timing.batchDetailReadTimeoutSeconds(30), "封顶 900s");
        // 逐条那条公式一个字都不能动（既有单测钉的就是这些值）
        assertEquals(210, timing.readTimeoutSeconds(5, true));
        assertEquals(180, timing.readTimeoutSeconds(5, false));
        assertFalse(timing.batchDetailReadTimeoutSeconds(1) < timing.readTimeoutSeconds(1, true),
                "同样是『带详情』，批量公式的结果不该小于逐条公式");
    }

    // ==================== 夹具 ====================

    private void lenientReserve() {
        when(feign.reserveCrawlBudget(any(), any())).thenReturn(Result.success(Map.of(
                "reservationId", "R-t158-" + System.nanoTime(),
                "listPagesReserved", 1,
                "detailPagesReserved", TARGET,
                "listPagesRemaining", 50,
                "detailPagesRemaining", 100)));
        when(feign.finishCrawlBudget(any(), any())).thenReturn(Result.success(Map.of(
                "listPagesRefunded", 0, "detailPagesRefunded", 0,
                "listPagesRemaining", 50, "detailPagesRemaining", 100)));
    }

    private static void setField(CrawlTaskServiceImpl target, String name, boolean value) throws Exception {
        var field = CrawlTaskServiceImpl.class.getDeclaredField(name);
        field.setAccessible(true);
        field.setBoolean(target, value);
    }

    private void stubTask() {
        CrawlTask task = new CrawlTask();
        task.setId(1580L);
        task.setQuery("Python");
        task.setCity("长沙");
        task.setPlatform("zhipin");
        task.setPages(1);
        task.setTargetCount(TARGET);
        task.setStatus(CrawlTask.STATUS_RUNNING);
        task.setWithDetail(1);

        when(mapper.selectById(any())).thenReturn(task);
        doAnswer(invocation -> {
            CrawlTask inserted = invocation.getArgument(0);
            inserted.setId(1580L);
            return 1;
        }).when(mapper).insert(any(CrawlTask.class));
        when(mapper.update(any(), any())).thenReturn(1);
    }

    private CrawlStartRequest request(boolean withDetail) {
        CrawlStartRequest request = new CrawlStartRequest();
        request.setQuery("Python");
        request.setCity("长沙");
        request.setCount(TARGET);
        request.setPlatform("zhipin");
        request.setWithDetail(withDetail);
        return request;
    }

    /** 采集端 {@code pagination.detail} 的 Map 形状（CollectorClient 只负责搬运）。 */
    private Map<String, Object> detail(int attempted, int failed) {
        return detail(attempted, failed, null);
    }

    private Map<String, Object> detail(int attempted, int failed, String aborted) {
        Map<String, Object> detail = new HashMap<>();
        detail.put("enabled", true);
        detail.put("attempted", attempted);
        detail.put("ok", attempted - failed);
        detail.put("failed", failed);
        detail.put("aborted", aborted);
        return detail;
    }

    private List<Map<String, Object>> items(int size, String firstJdError) {
        List<Map<String, Object>> items = new ArrayList<>(size);
        for (int i = 1; i <= size; i++) {
            Map<String, Object> item = new HashMap<>();
            item.put("title", "Python 开发 " + i);
            item.put("security_id", "sid-" + i);
            item.put("source_url", "https://www.zhipin.com/job_detail/t158-" + i + ".html");
            if (firstJdError != null && i == 1) {
                item.put("jd_error", firstJdError);
            }
            items.add(item);
        }
        return items;
    }

    private Result<Map<String, Object>> ingestOk(int inserted, int withJd, int backfilled) {
        Map<String, Object> data = new HashMap<>();
        data.put("inserted", inserted);
        data.put("duplicated", TARGET - inserted);
        data.put("failed", 0);
        data.put("withJd", withJd);
        data.put("backfilled", backfilled);
        return Result.success(data);
    }

    /** 轮询截获额度结算请求体（{@code finishCrawlBudget} 的第二个参数）。 */
    private Map<String, Object> waitForBudgetBody() throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            for (var invocation : org.mockito.Mockito.mockingDetails(feign).getInvocations()) {
                if ("finishCrawlBudget".equals(invocation.getMethod().getName())) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> body = (Map<String, Object>) invocation.getArgument(0);
                    return body;
                }
            }
            Thread.sleep(200);
        }
        return null;
    }

    private LambdaUpdateWrapper<?> waitForFinishWrapper() throws InterruptedException {
        for (int i = 0; i < 60; i++) {
            for (var invocation : org.mockito.Mockito.mockingDetails(mapper).getInvocations()) {
                if (!"update".equals(invocation.getMethod().getName())) {
                    continue;
                }
                Object arg = invocation.getArgument(1);
                if (arg instanceof LambdaUpdateWrapper<?> wrapper && columns(wrapper).containsKey("status")) {
                    return wrapper;
                }
            }
            Thread.sleep(200);
        }
        return null;
    }

    private static Map<String, Object> columns(LambdaUpdateWrapper<?> wrapper) {
        Map<String, Object> out = new HashMap<>();
        if (wrapper == null) {
            return out;
        }
        String sqlSet = wrapper.getSqlSet();
        if (sqlSet == null) {
            return out;
        }
        Map<String, Object> values = wrapper.getParamNameValuePairs();
        var m = java.util.regex.Pattern
                .compile("(\\w+)=#\\{ew\\.paramNameValuePairs\\.(\\w+)}")
                .matcher(sqlSet);
        while (m.find()) {
            out.put(m.group(1), values.get(m.group(2)));
        }
        return out;
    }
}
