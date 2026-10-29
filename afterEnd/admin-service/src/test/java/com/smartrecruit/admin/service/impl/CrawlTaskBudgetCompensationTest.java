package com.smartrecruit.admin.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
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
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.mockito.ArgumentCaptor;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * 决策 1：补偿语义的健壮性单测。
 *
 * <p>跨服务做不到同事务，所以 admin 预占额度、任务建行失败就全额退回，
 * 保证"净占用恒为 0"。这一类用例验的是<b>补偿正确性</b>，不是 InnoDB 锁，
 * 所以沿用 {@link CrawlTaskBatchingTest} 的 mock 编排方式（{@link CollectorClient}、
 * {@link JobFeignClient} 都是假实现，不发任何真实请求、不消耗任何平台风控额度）。
 *
 * <h3>两条用例</h3>
 * <ul>
 *   <li>{@link #insertFailsTriggersFullRefund_netOccupationZero()}：insert 失败 → 触发退回 →
 *       上报用量 0 → 全额退回 → 净占用 = 0（前后余额一致），且退回成功<b>不计失败</b>；</li>
 *   <li>{@link #refundFailureIsLoggedAndCounted()}：insert 失败且<b>退回也失败</b>
 *       （模拟 Redis/DB 异常）→ 必须 WARN + 计数，不能静默吞掉。</li>
 * </ul>
 */
class CrawlTaskBudgetCompensationTest {

    private static final int ITEM_COUNT = 6;
    private static final int BATCH_SIZE = 2;

    private CrawlTaskMapper mapper;
    private CollectorClient collector;
    private JobFeignClient feign;
    private CrawlTaskServiceImpl service;

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        // 与 CrawlTaskBatchingTest 同款：脱离 Spring 跑单测时手工灌表元数据，不改任何业务行为。
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, CrawlTask.class);
    }

    @BeforeEach
    void setUp() {
        mapper = mock(CrawlTaskMapper.class);
        collector = mock(CollectorClient.class);
        feign = mock(JobFeignClient.class);
        CrawlTimingProperties timing = new CrawlTimingProperties(180, 1, 1, BATCH_SIZE);
        service = new CrawlTaskServiceImpl(mapper, collector, feign, new ObjectMapper(), timing);
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    @Test
    @DisplayName("决策1·用例A：insert 失败 → 触发全额退回 → 净占用=0（上报用量=0，余额前后一致），退回成功不计失败")
    void insertFailsTriggersFullRefund_netOccupationZero() {
        stubTask();
        when(feign.reserveCrawlBudget(any(), any())).thenReturn(reserveOk());
        when(feign.finishCrawlBudget(any(), any())).thenReturn(finishOk());
        // 任务行建不起来 = 这一批一页都不会抓，应当触发 0 页退回。
        doThrow(new RuntimeException("模拟 insert 失败")).when(mapper).insert(any(CrawlTask.class));

        // start() 在 insert 抛错后应当把异常抛回调用方（任务没建起来）。
        assertThrows(RuntimeException.class, () -> service.start(request(ITEM_COUNT, true), "Bearer t"));

        // 关键的"净占用=0"证明：结算上报的用量必须是 0（全额退回），
        // 即 reserve 了多少就退回多少，前后余额一致。
        ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(feign).finishCrawlBudget(body.capture(), any());
        assertEquals(0, body.getValue().get("listPagesUsed"), "列表页应上报 0（全额退回）");
        assertEquals(0, body.getValue().get("detailPagesUsed"), "详情页应上报 0（全额退回）");
        // 退回成功：不应记失败计数。
        assertEquals(0, service.budgetRefundFailures.get());
        // 只退了一次（insert 失败路径，没有后台任务结算）。
        verify(feign, times(1)).finishCrawlBudget(any(), any());
    }

    @Test
    @DisplayName("决策1·用例B：insert 失败且退回也失败 → 必须 WARN + 计数，不能静默")
    void refundFailureIsLoggedAndCounted() {
        stubTask();
        when(feign.reserveCrawlBudget(any(), any())).thenReturn(reserveOk());
        when(feign.finishCrawlBudget(any(), any())).thenThrow(new RuntimeException("模拟 Redis 异常"));
        doThrow(new RuntimeException("模拟 insert 失败")).when(mapper).insert(any(CrawlTask.class));

        ListAppender<ILoggingEvent> appender = attachAppender();
        try {
            assertThrows(RuntimeException.class, () -> service.start(request(ITEM_COUNT, true), "Bearer t"));

            // 退回失败必须留下告警日志，绝不能静默。
            boolean warned = appender.list.stream()
                    .anyMatch(e -> e.getLevel() == Level.WARN
                            && e.getFormattedMessage().contains("不退回"));
            assertTrue(warned,
                    "退回失败必须打 WARN（含'不退回'），不能静默；实际日志：" + appender.list);
            // 且必须被计数（决策 1：WARN + 计数）。
            assertEquals(1, service.budgetRefundFailures.get());
        } finally {
            detachAppender(appender);
        }
    }

    // ==================== 日志捕获 ====================

    private static ListAppender<ILoggingEvent> attachAppender() {
        Logger logger = (Logger) LoggerFactory.getLogger(CrawlTaskServiceImpl.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    private static void detachAppender(ListAppender<ILoggingEvent> appender) {
        Logger logger = (Logger) LoggerFactory.getLogger(CrawlTaskServiceImpl.class);
        logger.detachAppender(appender);
        appender.stop();
    }

    // ==================== 夹具 ====================

    private void stubTask() {
        CrawlTask task = new CrawlTask();
        task.setId(901L);
        task.setQuery("Java");
        task.setCity("广州");
        task.setPlatform("zhipin");
        task.setPages(1);
        task.setTargetCount(ITEM_COUNT);
        task.setStatus(CrawlTask.STATUS_RUNNING);
        task.setWithDetail(1);

        when(mapper.selectById(any())).thenReturn(task);
        doThrow(new RuntimeException("模拟 insert 失败")).when(mapper).insert(any(CrawlTask.class));
        when(mapper.update(any(), any())).thenReturn(1);
    }

    /** 预占成功夹具。 */
    private Result<Map<String, Object>> reserveOk() {
        Map<String, Object> data = new HashMap<>();
        data.put("reservationId", "R-comp-" + System.nanoTime());
        data.put("listPagesReserved", 1);
        data.put("detailPagesReserved", ITEM_COUNT);
        data.put("listPagesRemaining", 59);
        data.put("detailPagesRemaining", 150 - ITEM_COUNT);
        return Result.success(data);
    }

    /** 结算成功夹具。 */
    private Result<Map<String, Object>> finishOk() {
        Map<String, Object> data = new HashMap<>();
        data.put("listPagesRefunded", 0);
        data.put("detailPagesRefunded", 0);
        data.put("listPagesRemaining", 60);
        data.put("detailPagesRemaining", 150);
        return Result.success(data);
    }

    private CrawlStartRequest request(int count, boolean withDetail) {
        CrawlStartRequest request = new CrawlStartRequest();
        request.setQuery("Java");
        request.setCity("广州");
        request.setCount(count);
        request.setPlatform("zhipin");
        request.setWithDetail(withDetail);
        return request;
    }
}
