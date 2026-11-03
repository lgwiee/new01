package com.smartrecruit.admin.controller;

import com.smartrecruit.admin.client.JobFeignClient;
import com.smartrecruit.common.result.Result;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

/**
 * T162：管理端入口的两件事 —— <b>拒绝对外要说 409</b>、<b>force 默认必须是 false</b>。
 *
 * <h3>为什么这层也要测</h3>
 * 护栏本体在 job-service（{@link com.smartrecruit.job.service.impl.OfflineSweepGuardT162Test}），
 * 但"被拒绝"能否被操作人看见，取决于本层有没有把 body.code=409 翻成真 HTTP 409：
 * 若这里照常回 {@code 200}，curl 和监控都会认为"执行成功"，而库里一行没动 ——
 * 那是个比"报错"更难查的假象。
 *
 * <p>另有一条不写在代码里就没人会记得的默认值：{@code force} 默认 false。
 * 若哪天有人把它改成 {@code defaultValue = "true"}，"忘记传参"就等于"默认强拆"，
 * 护栏会在第一次被调用时失效，而且<b>不会报任何错</b>。
 */
@ExtendWith(MockitoExtension.class)
class AdminJobOfflineSweepControllerT162Test {

    @Mock private JobFeignClient jobFeignClient;

    @Test
    @DisplayName("超阈值拒绝：body.code=409 → 对外真 HTTP 409，且文案原样透传")
    void rejected_mapsToHttp409() {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("candidates", 1565L);
        detail.put("totalActive", 1637L);
        detail.put("ratio", 0.956d);
        detail.put("rejected", true);
        Result<Map<String, Object>> rejected = new Result<>(409,
                "拒绝执行岗位下架扫描：候选 1565 / 在招 1637 = 95.6%，超过阈值 30%。", detail);

        given(jobFeignClient.offlineStale(7, false, "manual")).willReturn(rejected);

        AdminJobOfflineSweepController controller = new AdminJobOfflineSweepController(jobFeignClient);
        ResponseEntity<Result<Map<String, Object>>> resp = controller.sweep(7, false);

        assertEquals(HttpStatus.CONFLICT, resp.getStatusCode());
        assertNotNull(resp.getBody());
        assertEquals(409, resp.getBody().getCode());
        assertTrue(resp.getBody().getMessage().contains("1565"));
        // 数字要能取到：审计与前端提示都靠它，不能只留一句人话。
        assertEquals(1565L, resp.getBody().getData().get("candidates"));
    }

    @Test
    @DisplayName("正常执行：HTTP 200，offline 行数原样透传")
    void executed_returns200() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", 7);
        data.put("candidates", 100L);
        data.put("totalActive", 1000L);
        data.put("ratio", 0.1d);
        data.put("offline", 100);
        given(jobFeignClient.offlineStale(7, false, "manual")).willReturn(Result.success(data));

        AdminJobOfflineSweepController controller = new AdminJobOfflineSweepController(jobFeignClient);
        ResponseEntity<Result<Map<String, Object>>> resp = controller.sweep(7, false);

        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertEquals(200, resp.getBody().getCode());
        assertEquals(100, resp.getBody().getData().get("offline"));
    }

    @Test
    @DisplayName("调用链固定带 trigger=manual 且 force 由入参决定（不被本层偷偷改成 true）")
    void triggerIsManual_andForceIsPassedThrough() {
        given(jobFeignClient.offlineStale(7, false, "manual")).willReturn(Result.success(Map.of()));

        new AdminJobOfflineSweepController(jobFeignClient).sweep(7, false);

        verify(jobFeignClient).offlineStale(7, false, "manual");
    }

    @Test
    @DisplayName("预览：直接透传 job-service 的结果，不做二次加工")
    void preview_passesThrough() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", 7);
        data.put("candidates", 1565L);
        data.put("totalActive", 1637L);
        data.put("ratio", 0.956d);
        data.put("wouldBeRejected", true);
        given(jobFeignClient.offlineStalePreview(7)).willReturn(Result.success(data));

        Result<Map<String, Object>> resp = new AdminJobOfflineSweepController(jobFeignClient).preview(7);

        assertEquals(200, resp.getCode());
        assertEquals(1565L, resp.getData().get("candidates"));
        assertEquals(Boolean.TRUE, resp.getData().get("wouldBeRejected"));
    }
}
