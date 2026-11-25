package com.smartrecruit.common.result;

import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T222：两个新业务码到 HTTP 状态的映射（606 → 403、902 → 409）。
 *
 * <p>为什么这两个数必须单独钉住：前端 {@code request.js} 是**按 HTTP 状态**决定
 * 做什么的 ——
 * <ul>
 *   <li>606 若没翻成 403，登录页拿到的会是 200 或 500，"账号已被禁用"那句话
 *       要么被当成登录成功、要么被当成服务器故障；</li>
 *   <li>902 若没翻成 409，{@code ApplyQueue.vue} 里"保持弹窗打开、刷新文案、重新确认"
 *       那一支（判的是 {@code res.code === 902}，但拦截器要能把它原样带出来）就走不到，
 *       用户会看到一个普通失败，而不知道"你确认的那份文案已经变了"。</li>
 * </ul>
 * 这两个断言在 advice 层（{@link ResultStatusAdvice}）做，与 T170/T171 的表同一口径：
 * <b>body.code 一个字都不改，只改 HTTP 状态</b>。
 */
class HttpStatusSemanticsT222Test {

    @RestController
    static class DemoController {

        @GetMapping("/api/demo/disabled")
        public Result<Void> disabled() {
            // 控制器直接返回业务码这条路（登录接口抛的是同码的 BusinessException，见下一条）
            return Result.error(ResultCode.USER_DISABLED);
        }

        @GetMapping("/api/demo/disabled-thrown")
        public Result<Void> disabledThrown() {
            throw new BusinessException(ResultCode.USER_DISABLED);
        }

        @GetMapping("/api/demo/greeting-changed")
        public Result<Void> greetingChanged() {
            throw new BusinessException(ResultCode.APPLY_GREETING_CHANGED);
        }
    }

    private MockMvc mockMvc() {
        return MockMvcBuilders.standaloneSetup(new DemoController())
                // 必须显式注册：standaloneSetup 不扫包，漏了就会以"全 200"假通过
                .setControllerAdvice(new GlobalExceptionHandler(), new ResultStatusAdvice())
                .build();
    }

    @Test
    @DisplayName("606 账号已被禁用 → HTTP 403，body.code 仍是 606，文案不含字段名与封禁原因")
    void userDisabledMapsTo403() throws Exception {
        mockMvc().perform(get("/api/demo/disabled"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(606))
                .andExpect(jsonPath("$.message").value("账号已被禁用，请联系管理员"));
    }

    @Test
    @DisplayName("606 由异常抛出时同样是 403（登录接口走的就是这条路）")
    void userDisabledThrownMapsTo403() throws Exception {
        mockMvc().perform(get("/api/demo/disabled-thrown"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(606));
    }

    @Test
    @DisplayName("902 文案已更新 → HTTP 409，body.code 仍是 902")
    void greetingChangedMapsTo409() throws Exception {
        mockMvc().perform(get("/api/demo/greeting-changed"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(902))
                .andExpect(jsonPath("$.message").value("文案已更新，请重新确认"));
    }
}
