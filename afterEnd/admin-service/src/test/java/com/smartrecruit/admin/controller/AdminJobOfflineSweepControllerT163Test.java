package com.smartrecruit.admin.controller;

import com.smartrecruit.admin.client.JobFeignClient;
import com.smartrecruit.common.result.Result;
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
 * T163（四）：管理端两个下架扫描入口的 {@code days} 默认值必须是 <b>30</b>。
 *
 * <h3>为什么这一层要单独测</h3>
 * 默认值写在 {@code @RequestParam(defaultValue = ...)} 里，只有"请求真的不带参数"
 * 才会用上它 —— 直调方法测不到。而它一旦退回 7，后果不是报错：管理员点一下"预览"，
 * 看到候选数从 30 天的几十条变成 7 天的上千条，然后<b>以为采集坏了</b>。
 *
 * <p>所以断言两层：① admin → job 的 Feign 调用带的是 30；② 响应 {@code data.days}
 * 是 30（job-service 会把入参原样放进结果，运维看到的就是它）。
 *
 * <p>本单<b>不重启 8085</b>，线上 curl 拿到的还是旧默认值 —— 这个用例是当前唯一的证据，
 * 真机复验由 DSH 重启后进行。
 */
@ExtendWith(MockitoExtension.class)
class AdminJobOfflineSweepControllerT163Test {

    @Mock
    private JobFeignClient jobFeignClient;

    private MockMvc mvc() {
        return MockMvcBuilders
                .standaloneSetup(new AdminJobOfflineSweepController(jobFeignClient))
                .build();
    }

    @Test
    @DisplayName("D4 预览端点不带 days：Feign 收到 30，响应 data.days=30")
    void previewDefaultsTo30() throws Exception {
        given(jobFeignClient.offlineStalePreview(anyInt())).willAnswer(inv -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("days", inv.getArgument(0));
            data.put("candidates", 0L);
            return Result.success(data);
        });

        mvc().perform(post("/api/admin/jobs/offline-sweep/preview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.days").value(30));

        verify(jobFeignClient).offlineStalePreview(30);
    }

    @Test
    @DisplayName("D5 执行端点不带 days：Feign 收到 30，force 仍是 false、trigger 仍是 manual")
    void sweepDefaultsTo30() throws Exception {
        given(jobFeignClient.offlineStale(anyInt(), anyBoolean(), anyString())).willAnswer(inv -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("days", inv.getArgument(0));
            data.put("offline", 0);
            return Result.success(data);
        });

        mvc().perform(post("/api/admin/jobs/offline-sweep"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.days").value(30));

        verify(jobFeignClient).offlineStale(30, false, "manual");
    }

    @Test
    @DisplayName("D6 显式传 days=7 仍然尊重入参（默认值不等于写死）")
    void explicitDaysWins() throws Exception {
        given(jobFeignClient.offlineStalePreview(anyInt())).willAnswer(inv -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("days", inv.getArgument(0));
            return Result.success(data);
        });

        mvc().perform(post("/api/admin/jobs/offline-sweep/preview").param("days", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.days").value(7));

        verify(jobFeignClient).offlineStalePreview(7);
    }
}
