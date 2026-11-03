package com.smartrecruit.job.controller;

import com.smartrecruit.job.service.JobService;
import com.smartrecruit.job.budget.CrawlBudgetService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T163（三）：{@code /internal/job/offline-stale} 两个端点的 {@code days} 默认值必须是 <b>30</b>。
 *
 * <h3>为什么要用 MockMvc，而不是"起服务 curl 一下"</h3>
 * 这两个端点的 {@code days} 是 {@code @RequestParam(defaultValue = ...)} ——
 * 默认值只在<b>请求没带这个参数</b>时由 Spring 的参数解析器填。直接调 Java 方法
 * （{@code controller.previewOfflineStale(7)}）永远测不到它：参数是人传进去的。
 * 所以这里必须走一次真实的 HTTP 参数绑定，才能证明"不带参数时拿到的是 30"。
 *
 * <p>另外，本单明确<b>不重启 8083</b>：线上跑的还是旧代码，curl 打过去只会看到旧默认值。
 * 这个测试是当前唯一能证明"新默认值生效"的手段（真机验证由 DSH 重启后进行）。
 *
 * <p>断言两层：① 下游（{@code JobService}）收到的是 30；② 响应体 {@code data.days} 是 30
 * —— 因为"返回的 days"才是运维看到的那个数（job-service 会把它原样放进结果里）。
 */
@ExtendWith(MockitoExtension.class)
class InternalJobControllerT163Test {

    @Mock
    private JobService jobService;

    @Mock
    private CrawlBudgetService crawlBudgetService;

    private MockMvc mvc() {
        return MockMvcBuilders
                .standaloneSetup(new InternalJobController(jobService, crawlBudgetService))
                .build();
    }

    @Test
    @DisplayName("D1 预览端点不带 days：下游收到 30，响应 data.days=30")
    void previewDefaultsTo30() throws Exception {
        given(jobService.previewOfflineSweep(anyInt())).willAnswer(inv -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("days", inv.getArgument(0));
            data.put("candidates", 0);
            return data;
        });

        mvc().perform(post("/internal/job/offline-stale/preview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.days").value(30));

        verify(jobService).previewOfflineSweep(30);
    }

    @Test
    @DisplayName("D2 执行端点不带 days：下游收到 30，force 仍是 false，trigger 仍是 manual")
    void sweepDefaultsTo30() throws Exception {
        given(jobService.offlineStaleJobs(anyInt(), anyBoolean(), anyString())).willAnswer(inv -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("days", inv.getArgument(0));
            data.put("offline", 0);
            return data;
        });

        mvc().perform(post("/internal/job/offline-stale"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.days").value(30));

        verify(jobService).offlineStaleJobs(30, false, "manual");
    }

    @Test
    @DisplayName("D3 显式传 days=7 仍然尊重入参（默认值不等于写死）")
    void explicitDaysWins() throws Exception {
        given(jobService.previewOfflineSweep(anyInt())).willAnswer(inv -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("days", inv.getArgument(0));
            return data;
        });

        mvc().perform(post("/internal/job/offline-stale/preview").param("days", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.days").value(7));

        verify(jobService).previewOfflineSweep(7);
    }
}
