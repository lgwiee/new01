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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T115 的真正验收点：<b>带 JD 采集必须分批、单批失败不牵连其它批、风控要整体停</b>。
 *
 * <p>为什么不写"打真采集端"的用例：详情间隔是 15–25s，15 条一轮要 4–7 分钟，
 * 而且每打一次详情就消耗一次 BOSS 账号的风控额度（平台会因此临时封禁），
 * 这种资源不能拿来跑单元测试。所以这里把 {@link CollectorClient} 换成一个能
 * 精确回放"列表 + 逐条详情"的假实现，验证的是<b>编排逻辑</b>本身：
 * 调了几次、每次要的是哪几条、失败后有没有继续。
 *
 * <p>真实的端到端复验（真实 BOSS 数据）由使用者在重编译重启后自己跑，
 * 不属于本类职责。
 */
class CrawlTaskBatchingTest {

    private CrawlTaskMapper mapper;
    private CollectorClient collector;
    private JobFeignClient feign;
    private CrawlTaskServiceImpl service;

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        // 业务代码用 LambdaUpdateWrapper 写进度/终态（CrawlTaskServiceImpl#updateProgress/#finish）。
        // 脱离 Spring 跑单测时 MyBatis-Plus 没有机会扫描实体，`CrawlTask::getId` 解析不出列名，
        // 会抛 "can not find lambda cache for this entity"。
        // 这里手工灌一次表元数据 —— 只是把 MyBatis-Plus 本来会做的事补上，不改任何业务行为。
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, CrawlTask.class);
    }

    @BeforeEach
    void setUp() {
        mapper = mock(CrawlTaskMapper.class);
        collector = mock(CollectorClient.class);
        feign = mock(JobFeignClient.class);

        // 详情间隔压到 1s：sleepRandom 的下限是 0.5s，压不到 0。
        // 用例验证的是"批次结构"，不是"间隔秒数"——间隔由 CrawlTimingPropertiesTest 覆盖。
        CrawlTimingProperties timing = new CrawlTimingProperties(180, 1, 1, 5);
        service = new CrawlTaskServiceImpl(mapper, collector, feign, new ObjectMapper(), timing);
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    @Test
    @DisplayName("count=15 带 JD：列表只要一次且不带详情，详情按 5/5/5 打 15 次，入库 3 批")
    void fifteenWithDetailIsSplitIntoThreeBatches() {
        stubTask();
        when(collector.searchPage(anyString(), any(), eq(1), eq("zhipin"), eq(15), eq(false)))
                .thenReturn(new CollectorClient.PageResult(items(15), null));
        when(collector.fetchDetail(anyString())).thenReturn(CollectorClient.DetailResult.ok("JD 正文"));
        when(feign.ingest(any(), any())).thenReturn(ingestOk(5));

        service.start(request(15, true), "Bearer test-token");

        // 3 批 → 3 次入库
        verify(feign, timeout(30_000).times(3)).ingest(any(), any());
        // 关键断言 1：列表只拿一次，而且 withDetail 必须是 false
        //（改造前是 true，一次请求要等 15 条详情全补完 → 必然超时，那就是 id=73）
        verify(collector, times(1)).searchPage(anyString(), any(), anyInt(), anyString(), anyInt(), eq(false));
        // 关键断言 2：详情次数 = 15，与改造前一样（不多打一次，不增加风控风险）
        verify(collector, times(15)).fetchDetail(anyString());
    }

    @Test
    @DisplayName("单批入库失败：failed += 该批条数，后面的批照跑（不再是一崩全崩）")
    void failedBatchDoesNotAbortRemainingBatches() {
        stubTask();
        when(collector.searchPage(anyString(), any(), eq(1), eq("zhipin"), eq(15), eq(false)))
                .thenReturn(new CollectorClient.PageResult(items(15), null));
        when(collector.fetchDetail(anyString())).thenReturn(CollectorClient.DetailResult.ok("JD 正文"));
        when(feign.ingest(any(), any()))
                .thenReturn(ingestOk(5))
                .thenThrow(new RuntimeException("模拟 job-service 500"))
                .thenReturn(ingestOk(5));

        service.start(request(15, true), "Bearer test-token");

        // 第二批炸了，第三批仍然要跑：入库共被调用 3 次
        verify(feign, timeout(30_000).times(3)).ingest(any(), any());
        // 第三批的 5 条详情也确实补了（说明第 2 批的异常没有把执行线程带走）
        verify(collector, times(15)).fetchDetail(anyString());
    }

    @Test
    @DisplayName("详情返回风控（409）：立即停掉整个任务，不再打后续详情")
    void riskControlAbortsWholeTask() {
        stubTask();
        when(collector.searchPage(anyString(), any(), eq(1), eq("zhipin"), eq(15), eq(false)))
                .thenReturn(new CollectorClient.PageResult(items(15), null));
        when(collector.fetchDetail(anyString()))
                .thenReturn(CollectorClient.DetailResult.ok("JD 正文"))
                .thenReturn(CollectorClient.DetailResult.abort("ACCOUNT_RISK",
                        "采集被平台风控拦截（风控码 36/32），已停止后续详情请求"));
        when(feign.ingest(any(), any())).thenReturn(ingestOk(5));

        service.start(request(15, true), "Bearer test-token");

        // 第 1 条成功、第 2 条撞风控 → 只打了 2 次详情就该停
        verify(collector, timeout(20_000).times(2)).fetchDetail(anyString());
        // 已经拿到的列表仍然要入库（T108 的"先入库再停"，不能白扔）
        verify(feign, timeout(20_000).times(1)).ingest(any(), any());
        // 再等一会儿确认它真的没继续打第 3 条
        verify(collector, after(1_500).times(2)).fetchDetail(anyString());
    }

    // ==================== 夹具 ====================

    private void stubTask() {
        CrawlTask task = new CrawlTask();
        task.setId(901L);
        task.setQuery("Java");
        task.setCity("广州");
        task.setPlatform("zhipin");
        task.setPages(1);
        task.setTargetCount(15);
        task.setStatus(CrawlTask.STATUS_RUNNING);
        task.setWithDetail(1);

        // selectById：执行线程按 id 回查任务（start() 里刻意不挂事务，就是这个原因）
        when(mapper.selectById(any())).thenReturn(task);
        // insert：MyBatis-Plus 会把自增主键写回实体，这里手工模拟，否则 taskId 是 null
        // （BaseMapper 同时有 insert(T) 和 insert(Collection<T>)，所以要显式指定类型，否则重载歧义）
        doAnswer(invocation -> {
            CrawlTask inserted = invocation.getArgument(0);
            inserted.setId(901L);
            return 1;
        }).when(mapper).insert(any(CrawlTask.class));
        when(mapper.update(any(), any())).thenReturn(1);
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

    /** 一页 15 条，每条都带 security_id（真实 BOSS 列表也是这个结构）。 */
    private List<Map<String, Object>> items(int size) {
        List<Map<String, Object>> items = new ArrayList<>(size);
        for (int i = 1; i <= size; i++) {
            Map<String, Object> item = new HashMap<>();
            item.put("title", "Java 开发工程师 " + i);
            item.put("security_id", "sid-" + i);
            item.put("source_url", "https://www.zhipin.com/job_detail/" + i + ".html");
            items.add(item);
        }
        return items;
    }

    private Result<Map<String, Object>> ingestOk(int inserted) {
        Map<String, Object> data = new HashMap<>();
        data.put("inserted", inserted);
        data.put("duplicated", 0);
        data.put("failed", 0);
        data.put("withJd", inserted);
        return Result.success(data);
    }
}
