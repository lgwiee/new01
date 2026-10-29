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
import org.mockito.ArgumentCaptor;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T155 任务 2 的验收点：<b>列表页数只能记一次</b>。
 *
 * <h3>为什么不能只断言"上报值"</h3>
 * {@code settleBudget} 上报的是 {@code Math.min(usage.listPages, hold.listReserved())}
 * —— 一旦实际用量超过预占，封顶会把差异**吃掉**。也就是说：
 * 预占 1 页、实际 1 页、双计成 2 页，上报值同样是 1，断言不出来。
 * 所以夹具必须构造成"<b>预占 3 页，但只真打 1 页</b>"，让 usage 落在预占之内：
 * <ul>
 *   <li>正确实现：usage=1 → 上报 1；</li>
 *   <li>双计：usage=2 → 上报 2（1 != 2，测试红）。</li>
 * </ul>
 *
 * <h3>为什么这个夹具不打真采集端</h3>
 * 与 {@link CrawlTaskBatchingTest} 同理：每一次 searchPage 都是一次真实平台访问，
 * 会消耗账号的风控额度，不能拿来跑单元测试。这里把 {@link CollectorClient}
 * 换成"第一页就返回空列表"的假实现，验证的是计数口径本身。
 */
class CrawlListPageUsageTest {

    /** 预占页数：故意大于实际页数，避免封顶掩盖双计。 */
    private static final int RESERVED_PAGES = 3;

    private CrawlTaskMapper mapper;
    private CollectorClient collector;
    private JobFeignClient feign;
    private CrawlTaskServiceImpl service;

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        // 同 CrawlTaskBatchingTest：脱离 Spring 跑单测时 MyBatis-Plus 没机会扫描实体，
        // LambdaUpdateWrapper 解析不出列名会抛 "can not find lambda cache for this entity"。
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

        CrawlTimingProperties timing = new CrawlTimingProperties(180, 1, 1, 5);
        service = new CrawlTaskServiceImpl(mapper, collector, feign, new ObjectMapper(), timing);
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    @Test
    @DisplayName("列表页数只记一次：预占 3 页、实际 1 页时上报 listPagesUsed=1（不是 2）")
    void listPagesCountedOncePerRequest() {
        stubTask();
        // 第一页就没有数据 → 提前 break。真打 1 次，预占 3 次。
        when(collector.searchPage(anyString(), any(), anyInt(), anyString(), anyInt(), eq(false)))
                .thenReturn(new CollectorClient.PageResult(Collections.emptyList(), null));

        service.start(request(RESERVED_PAGES, false), "Bearer test-token");

        // 只在调用前 ++ 的地方计数，所以封装层拿到的必须是 1。
        ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(feign, timeout(10_000).times(1)).finishCrawlBudget(body.capture(), any());
        assertEquals(1, body.getValue().get("listPagesUsed"),
                "一页只能记一次：改造前 searchPage 前后各 ++ 一次，这里会拿到 2，"
                        + "并让 settleBudget 误判『实际用量超过预占』刷 WARN");
        // 同时确认"确实只打了一页"—— 这个断言是上面那个数值可信的前提。
        verify(collector, times(1)).searchPage(anyString(), any(), anyInt(), anyString(), anyInt(), eq(false));
    }

    // ==================== 夹具 ====================

    private void stubTask() {
        CrawlTask task = new CrawlTask();
        task.setId(902L);
        task.setQuery("Java");
        task.setCity("广州");
        task.setPlatform("zhipin");
        task.setPages(RESERVED_PAGES);
        task.setTargetCount(RESERVED_PAGES * 15);
        task.setStatus(CrawlTask.STATUS_RUNNING);
        task.setWithDetail(0);

        when(mapper.selectById(any())).thenReturn(task);
        doAnswer(invocation -> {
            CrawlTask inserted = invocation.getArgument(0);
            inserted.setId(902L);
            return 1;
        }).when(mapper).insert(any(CrawlTask.class));
        when(mapper.update(any(), any())).thenReturn(1);
    }

    /** 只给 pages，不给 count —— 走"旧前端兼容"分支，页数就是预占页数。 */
    private CrawlStartRequest request(int pages, boolean withDetail) {
        CrawlStartRequest request = new CrawlStartRequest();
        request.setQuery("Java");
        request.setCity("广州");
        request.setPages(pages);
        request.setPlatform("zhipin");
        request.setWithDetail(withDetail);
        return request;
    }

    private Result<Map<String, Object>> reserveOk() {
        Map<String, Object> data = new HashMap<>();
        data.put("reservationId", "R-t155-" + System.nanoTime());
        data.put("listPagesReserved", RESERVED_PAGES);
        data.put("detailPagesReserved", 0);
        data.put("listPagesRemaining", 60 - RESERVED_PAGES);
        data.put("detailPagesRemaining", 150);
        return Result.success(data);
    }

    private Result<Map<String, Object>> finishOk() {
        Map<String, Object> data = new HashMap<>();
        data.put("listPagesRefunded", 0);
        data.put("detailPagesRefunded", 0);
        data.put("listPagesRemaining", 60);
        data.put("detailPagesRemaining", 150);
        return Result.success(data);
    }
}
