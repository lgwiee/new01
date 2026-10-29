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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T154 的接线验收：<b>「detail 全部取不到正文」这件事必须真的写到 crawl_task 行上</b>。
 *
 * <p>{@link CrawlTaskDetailNoteTest} 验的是文案与判定函数，本类验的是<b>接线</b>：
 * 批次里的失败数有没有被带回 {@code runTask}、终态那次 UPDATE 到底 set 了什么。
 *
 * <p><b>为什么非要单独写这一条</b>：第一次实跑（2026-10-29 16:10，taskId=99）就翻在这里 ——
 * 文案函数全绿、开关日志也打了 true，但 {@code enrichAndIngest} 只把失败数加在方法内的
 * local 变量上，忘了 {@code outcome.detailFailed++}，于是任务级看到的是
 * {@code attempted=1 / failed=0} → 备注为空 → 状态仍是"成功"。
 * <b>纯函数单测抓不到这种漏</b>，必须让真实的 {@code start() → 执行线程} 跑一遍。
 *
 * <p>本类不碰网络、不碰数据库、不烧任何采集额度：CollectorClient 是假的，
 * Mapper 是 mock，只把"终态 UPDATE 的参数"截下来断言。
 */
class CrawlTaskDetailFailureWiringTest {

    private static final int ITEM_COUNT = 2;
    /** 采集端对"正文为空/过短"的真实回包（16:02 实测原文）。 */
    private static final String COLLECTOR_CODE = "UNKNOWN";
    private static final String COLLECTOR_MESSAGE = "详情未取到或正文过短（不足 80 字符）";
    /** 采集端安全阀的人话原文（风控码口径）。 */
    private static final String ABORT_HUMAN = "平台风控码 36，立即停止（不再继续请求）";

    private CrawlTaskMapper mapper;
    private CollectorClient collector;
    private JobFeignClient feign;
    private CrawlTaskServiceImpl service;

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        // LambdaUpdateWrapper 脱离 Spring 时需要实体表元数据（与 CrawlTaskBatchingTest 同因）
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, CrawlTask.class);
    }

    @BeforeEach
    void setUp() {
        mapper = mock(CrawlTaskMapper.class);
        collector = mock(CollectorClient.class);
        feign = mock(JobFeignClient.class);

        when(feign.reserveCrawlBudget(any(), any())).thenReturn(reserveOk());
        when(feign.finishCrawlBudget(any(), any())).thenReturn(finishOk());

        // 间隔压到 1s（sleepRandom 的硬下限）—— 2 条 = 1 次间隔，够快
        CrawlTimingProperties timing = new CrawlTimingProperties(180, 1, 1, 5);
        service = new CrawlTaskServiceImpl(mapper, collector, feign, new ObjectMapper(), timing);
        // 单测没有 Spring，@Value 不会注入 → 字段是 boolean 的默认值 false。
        // 生产默认是 true（@Value 的 ":true"），所以这里必须显式打开，
        // 否则测的是"开关关闭"那条分支（第二条用例才需要它）。
        try {
            setSwitch(service, true);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    @Test
    @DisplayName("detail 全失败：终态 UPDATE 必须是「失败」+ error_message 写明条数与首个原因")
    void allDetailFailedWritesStatusAndMessage() throws Exception {
        stubTask();
        when(collector.searchPage(anyString(), any(), eq(1), eq("zhipin"), eq(ITEM_COUNT), eq(false)))
                .thenReturn(new CollectorClient.PageResult(items(ITEM_COUNT), null));
        // 关键：每一条都失败，且失败类型是"这一条没取到"（不是风控 → 不该中止）
        when(collector.fetchDetail(anyString()))
                .thenReturn(CollectorClient.DetailResult.failed(COLLECTOR_CODE, COLLECTOR_MESSAGE));
        // 入库回报：一条 JD 都没有
        when(feign.ingest(any(), any())).thenReturn(ingestOk(ITEM_COUNT, 0));

        service.start(request(), "Bearer test-token");

        // 等终态写入（它是执行线程里最后一条 update）
        verify(mapper, timeout(30_000).atLeastOnce()).update(any(), any());

        LambdaUpdateWrapper<?> finish = waitForFinishWrapper();
        assertNotNull(finish, "没抓到终态 UPDATE，用例失效");
        Map<String, Object> written = columns(finish);
        assertEquals(CrawlTask.STATUS_FAILED, written.get("status"),
                "detail 一条都没拿到 JD 时，任务状态不许再是『成功』");
        String note = String.valueOf(written.get("error_message"));
        assertTrue(note.startsWith("带 JD 采集失败：detail attempted=" + ITEM_COUNT + ", ok=0, failed=" + ITEM_COUNT),
                "error_message 要写清 attempted/ok/failed 三个数，实际=" + note);
        assertTrue(note.contains(COLLECTOR_CODE), "error_message 要带首个原因的错误码，实际=" + note);
        assertTrue(note.contains("正文"), "UNKNOWN 必须被翻译成『正文为空/过短』，实际=" + note);
        assertTrue(note.contains("采集端未给出原因"),
                "T157：没有安全阀、没有具体码时才允许退到 UNKNOWN，且必须写明是『未给出原因』，实际=" + note);
    }

    @Test
    @DisplayName("detail 全失败但开关关闭：终态 UPDATE 仍是「成功」+ error_message 为空（可回退）")
    void switchOffKeepsLegacyBehaviour() throws Exception {
        // 开关是 @Value 注入的字段，单测里没有 Spring，直接按"关闭"重建一个实例
        stubTask();
        when(collector.searchPage(anyString(), any(), eq(1), eq("zhipin"), eq(ITEM_COUNT), eq(false)))
                .thenReturn(new CollectorClient.PageResult(items(ITEM_COUNT), null));
        when(collector.fetchDetail(anyString()))
                .thenReturn(CollectorClient.DetailResult.failed(COLLECTOR_CODE, COLLECTOR_MESSAGE));
        when(feign.ingest(any(), any())).thenReturn(ingestOk(ITEM_COUNT, 0));

        CrawlTaskServiceImpl legacy = new CrawlTaskServiceImpl(mapper, collector, feign,
                new ObjectMapper(), new CrawlTimingProperties(180, 1, 1, 5));
        setSwitch(legacy, false);
        try {
            legacy.start(request(), "Bearer test-token");
            verify(mapper, timeout(30_000).atLeastOnce()).update(any(), any());

            LambdaUpdateWrapper<?> finish = waitForFinishWrapper();
            assertNotNull(finish);
            Map<String, Object> written = columns(finish);
            assertEquals(CrawlTask.STATUS_SUCCESS, written.get("status"),
                    "开关关闭时必须与改造前逐字一致：仍然是『成功』");
            assertEquals(null, written.get("error_message"),
                    "开关关闭时 error_message 必须保持 NULL（这就是 T97 那条任务的样子）");
        } finally {
            legacy.shutdown();
        }
    }

    @Test
    @DisplayName("T157：安全阀掐断 → error_message 用采集端原文，且计数不虚报 ok")
    void abortedReasonLandsInErrorMessage() throws Exception {
        stubTask();
        when(collector.searchPage(anyString(), any(), eq(1), eq("zhipin"), eq(ITEM_COUNT), eq(false)))
                .thenReturn(new CollectorClient.PageResult(items(ITEM_COUNT), null));
        // 第 1 条普通失败、第 2 条撞风控 → 安全阀掐断整个任务
        when(collector.fetchDetail(anyString()))
                .thenReturn(CollectorClient.DetailResult.failed(COLLECTOR_CODE, COLLECTOR_MESSAGE))
                .thenReturn(CollectorClient.DetailResult.abort("HTTP_409", ABORT_HUMAN));
        when(feign.ingest(any(), any())).thenReturn(ingestOk(ITEM_COUNT, 0));

        service.start(request(), "Bearer test-token");

        verify(mapper, timeout(30_000).atLeastOnce()).update(any(), any());
        LambdaUpdateWrapper<?> finish = waitForFinishWrapper();
        assertNotNull(finish, "没抓到终态 UPDATE，用例失效");
        Map<String, Object> written = columns(finish);

        // T154 定的口径：岗位入库了就算"成功"，但原因绝不能吞（这是绿色任务里唯一的解释）
        assertEquals(CrawlTask.STATUS_SUCCESS, written.get("status"));
        // T157：aborted 优先于首个 jd_error；ok 必须是真实成功数 0，不能是 attempted-failed 之外的臆测
        assertEquals("带 JD 采集已中止：detail attempted=2, ok=0, failed=2；采集端原因：" + ABORT_HUMAN,
                String.valueOf(written.get("error_message")));
    }

    // ==================== 夹具 ====================

    /** 反射改开关：单测没有 Spring 容器，@Value 不会注入。 */
    private static void setSwitch(CrawlTaskServiceImpl target, boolean value) throws Exception {
        var field = CrawlTaskServiceImpl.class.getDeclaredField("detailViaBridgeEnabled");
        field.setAccessible(true);
        field.setBoolean(target, value);
    }

    /**
     * 轮询截获"终态那次" update 的 wrapper。
     *
     * <p>为什么不直接用 ArgumentCaptor 一次拿全：{@code updateProgress} 与 {@code finish} 用的是
     * 同一种 wrapper，只有 {@code finish} 会 set {@code status}。按"有没有 status 这一列"区分最稳。
     */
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

    /**
     * 把 {@code LambdaUpdateWrapper} 的 SET 子句还原成「列名 → 值」。
     *
     * <p>{@code getSqlSet()} 里长这样：{@code status=#{ew.paramNameValuePairs.MPGENVAL1},...}，
     * 而参数真值在 {@code getParamNameValuePairs()} 里以 {@code MPGENVAL1} 为键。
     * 只有把两边接起来才能断言"status 到底是几、error_message 到底写了什么"。
     */
    private static Map<String, Object> columns(LambdaUpdateWrapper<?> wrapper) {
        Map<String, Object> out = new HashMap<>();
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

    private void stubTask() {
        CrawlTask task = new CrawlTask();
        task.setId(997L);
        task.setQuery("Java");
        task.setCity("长沙");
        task.setPlatform("zhipin");
        task.setPages(1);
        task.setTargetCount(ITEM_COUNT);
        task.setStatus(CrawlTask.STATUS_RUNNING);
        task.setWithDetail(1);

        when(mapper.selectById(any())).thenReturn(task);
        doAnswer(invocation -> {
            CrawlTask inserted = invocation.getArgument(0);
            inserted.setId(997L);
            return 1;
        }).when(mapper).insert(any(CrawlTask.class));
        when(mapper.update(any(), any())).thenReturn(1);
    }

    private CrawlStartRequest request() {
        CrawlStartRequest request = new CrawlStartRequest();
        request.setQuery("Java");
        request.setCity("长沙");
        request.setCount(ITEM_COUNT);
        request.setPlatform("zhipin");
        request.setWithDetail(true);
        return request;
    }

    private List<Map<String, Object>> items(int size) {
        List<Map<String, Object>> items = new ArrayList<>(size);
        for (int i = 1; i <= size; i++) {
            Map<String, Object> item = new HashMap<>();
            item.put("title", "Java 开发工程师 " + i);
            item.put("security_id", "sid-" + i);
            item.put("source_url", "https://www.zhipin.com/job_detail/t154-" + i + ".html");
            items.add(item);
        }
        return items;
    }

    private Result<Map<String, Object>> ingestOk(int inserted, int withJd) {
        Map<String, Object> data = new HashMap<>();
        data.put("inserted", inserted);
        data.put("duplicated", 0);
        data.put("failed", 0);
        data.put("withJd", withJd);
        data.put("backfilled", 0);
        return Result.success(data);
    }

    private Result<Map<String, Object>> reserveOk() {
        Map<String, Object> data = new HashMap<>();
        data.put("reservationId", "R-t154-" + System.nanoTime());
        data.put("listPagesReserved", 1);
        data.put("detailPagesReserved", ITEM_COUNT);
        data.put("listPagesRemaining", 50);
        data.put("detailPagesRemaining", 100);
        return Result.success(data);
    }

    private Result<Map<String, Object>> finishOk() {
        Map<String, Object> data = new HashMap<>();
        data.put("listPagesRefunded", 0);
        data.put("detailPagesRefunded", 0);
        data.put("listPagesRemaining", 50);
        data.put("detailPagesRemaining", 100);
        return Result.success(data);
    }
}
