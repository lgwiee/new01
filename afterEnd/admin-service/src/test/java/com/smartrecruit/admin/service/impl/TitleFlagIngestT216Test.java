package com.smartrecruit.admin.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.admin.client.CollectorClient;
import com.smartrecruit.admin.client.JobFeignClient;
import com.smartrecruit.admin.config.CrawlTimingProperties;
import com.smartrecruit.admin.entity.TitleFlagLog;
import com.smartrecruit.admin.mapper.CrawlTaskMapper;
import com.smartrecruit.admin.mapper.TitleFlagLogMapper;
import com.smartrecruit.admin.service.TitleRuleCache;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.utils.TitleFilterRule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T216：采集入库前置打标的链路单测（三个入库分支都汇到同一个 ingest）。
 *
 * <p>夹具不发任何真实采集请求：{@link CollectorClient} / {@link JobFeignClient} /
 * 两个 Mapper 全是 mock，只验证"规则命中 → 是否入库 + 是否写标记"这一步。
 * 真库聚合（10 条命中同规则只 +1）由 DB 唯一键 + SQL 验收取证，见工单报告。
 */
class TitleFlagIngestT216Test {

    private static final long TASK_ID = 99L;
    private static final TitleFilterRule SALES = rule(1L, "销售", "flag");
    private static final TitleFilterRule CLEANER = rule(2L, "保洁", "drop");

    private JobFeignClient feign;
    private TitleRuleCache cache;
    private TitleFlagLogMapper logMapper;
    private CrawlTaskServiceImpl service;
    private Method ingest;

    @BeforeEach
    void setUp() throws Exception {
        feign = mock(JobFeignClient.class);
        cache = mock(TitleRuleCache.class);
        logMapper = mock(TitleFlagLogMapper.class);
        when(feign.ingest(anyString(), any(Map.class))).thenReturn(Result.success(Map.of()));

        service = new CrawlTaskServiceImpl(
                mock(CrawlTaskMapper.class), mock(CollectorClient.class), feign,
                new ObjectMapper(), new CrawlTimingProperties(180, 1, 1, 5));
        ReflectionTestUtils.setField(service, "titleRuleCache", cache);
        ReflectionTestUtils.setField(service, "titleFlagLogMapper", logMapper);

        ingest = CrawlTaskServiceImpl.class.getDeclaredMethod(
                "ingest", List.class, String.class, Long.class);
        ingest.setAccessible(true);
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    @Test
    @DisplayName("命中 flag：照常入库（JobFeign 仍收到该条），并写一条 title_flag_log")
    void flagHitStillIngestsAndLogs() throws Exception {
        when(cache.flagRules()).thenReturn(List.of(SALES));
        when(cache.dropRules()).thenReturn(List.of());
        ReflectionTestUtils.setField(service, "titleFilterEnforce", false);

        Map<String, Object> result = invoke(List.of(item("电话销售专员", "job-1")));

        assertEquals(Map.of(), result);
        ArgumentCaptor<Map<String, Object>> body = bodyCaptor();
        verify(feign).ingest(anyString(), body.capture());
        assertTrue(String.valueOf(body.getValue().get("rawText")).contains("电话销售专员"));

        ArgumentCaptor<TitleFlagLog> log = logCaptor();
        verify(logMapper).upsert(log.capture());
        assertEquals(TASK_ID, log.getValue().getTaskId());
        assertEquals(1L, log.getValue().getRuleId());
        assertEquals("flag", log.getValue().getAction());
        assertEquals("销售", log.getValue().getPattern());
        assertEquals("job-1", log.getValue().getSourceJobId());
    }

    @Test
    @DisplayName("未命中：入库内容与改造前一致，且不写任何标记")
    void noHitChangesNothing() throws Exception {
        when(cache.flagRules()).thenReturn(List.of(SALES));
        when(cache.dropRules()).thenReturn(List.of());
        ReflectionTestUtils.setField(service, "titleFilterEnforce", false);

        invoke(List.of(item("Java开发工程师", "job-2")));

        ArgumentCaptor<Map<String, Object>> body = bodyCaptor();
        verify(feign).ingest(anyString(), body.capture());
        assertTrue(String.valueOf(body.getValue().get("rawText")).contains("Java开发工程师"));
        verify(logMapper, never()).upsert(any());
    }

    @Test
    @DisplayName("drop + enforce=false：仍入库且打 drop 标（当前线上口径）")
    void dropWithEnforceFalseStillIngests() throws Exception {
        when(cache.flagRules()).thenReturn(List.of());
        when(cache.dropRules()).thenReturn(List.of(CLEANER));
        ReflectionTestUtils.setField(service, "titleFilterEnforce", false);

        invoke(List.of(item("办公楼保洁员", "job-3")));

        verify(feign).ingest(anyString(), any(Map.class));
        ArgumentCaptor<TitleFlagLog> log = logCaptor();
        verify(logMapper).upsert(log.capture());
        assertEquals(2L, log.getValue().getRuleId());
        assertEquals("drop", log.getValue().getAction());
    }

    @Test
    @DisplayName("drop + enforce=true：不调入库接口，但仍留下标记")
    void dropWithEnforceTrueSkipsIngest() throws Exception {
        when(cache.flagRules()).thenReturn(List.of());
        when(cache.dropRules()).thenReturn(List.of(CLEANER));
        ReflectionTestUtils.setField(service, "titleFilterEnforce", true);

        invoke(List.of(item("办公楼保洁员", "job-4")));

        verify(feign, never()).ingest(anyString(), any(Map.class));
        verify(logMapper).upsert(any(TitleFlagLog.class));
    }

    @Test
    @DisplayName("规则缓存不可用（无依赖/空规则）：完全走原路径，不打标")
    void missingRuleBeansDegradeToLegacy() throws Exception {
        ReflectionTestUtils.setField(service, "titleRuleCache", null);
        ReflectionTestUtils.setField(service, "titleFlagLogMapper", null);

        invoke(List.of(item("电话销售专员", "job-5")));

        verify(feign).ingest(anyString(), any(Map.class));
        assertFalse(logCalled(), "缓存未注入时不应产生标记写入");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> invoke(List<Map<String, Object>> items) throws Exception {
        return (Map<String, Object>) ingest.invoke(service, items, "Bearer test-token", TASK_ID);
    }

    @SuppressWarnings("unchecked")
    private ArgumentCaptor<Map<String, Object>> bodyCaptor() {
        return ArgumentCaptor.forClass(Map.class);
    }

    private ArgumentCaptor<TitleFlagLog> logCaptor() {
        return ArgumentCaptor.forClass(TitleFlagLog.class);
    }

    private boolean logCalled() {
        try {
            verify(logMapper).upsert(any(TitleFlagLog.class));
            return true;
        } catch (AssertionError e) {
            return false;
        }
    }

    private static Map<String, Object> item(String title, String jobId) {
        Map<String, Object> m = new java.util.HashMap<>();
        m.put("title", title);
        m.put("job_id", jobId);
        return m;
    }

    private static TitleFilterRule rule(long id, String pattern, String action) {
        TitleFilterRule r = new TitleFilterRule();
        r.setId(id);
        r.setPattern(pattern);
        r.setMatchType("contains");
        r.setAction(action);
        r.setEnabled(1);
        return r;
    }
}
