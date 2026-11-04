package com.smartrecruit.common.result;

import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T171 离线验收：「业务码 → HTTP 语义」映射表 + {@link BusinessException} 的落地效果。
 *
 * <p>与 {@code HttpStatusSemanticsT170Test} 的分工：那个类验的是 T170 的协议层 4xx
 * （404/405/415/400 家族、409/429、/internal 与 Feign 豁免），本类只验 T171 新增的那部分，
 * 以及它最容易踩坏的边界。
 *
 * <p><b>bod.ycode 一条都不许变</b>是本单的硬约束，所以每条断言都是
 * 「HTTP = 期望」+「code = 原来的业务码」两句一起写 —— 只验 HTTP 会漏掉"码被顺手改了"。
 *
 * <p>用 {@code standaloneSetup} 的理由同 T170：这层映射不依赖数据库/Nacos/Redis，
 * 起整个上下文只会把单测绑到一堆外部依赖上。
 */
class HttpStatusSemanticsT171Test {

    /** 假控制器：一条路径覆盖整张表，另一组覆盖"经异常处理器"的那条路。 */
    @RestController
    static class DemoController {

        /** 控制器直接 return 业务码（不经异常处理器）。 */
        @GetMapping("/api/demo/biz/{code}")
        public Result<Void> biz(@PathVariable("code") int code) {
            return Result.error(code, "业务失败" + code);
        }

        @GetMapping("/api/demo/pwd-error")
        public Result<Void> pwdError() {
            throw new BusinessException(ResultCode.PASSWORD_ERROR);
        }

        @GetMapping("/api/demo/username-taken")
        public Result<Void> usernameTaken() {
            throw new BusinessException(ResultCode.USER_ALREADY_EXISTS, "该用户名已被占用");
        }

        @GetMapping("/api/demo/resume-not-found")
        public Result<Void> resumeNotFound() {
            throw new BusinessException(ResultCode.RESUME_NOT_FOUND);
        }

        @GetMapping("/api/demo/job-not-found")
        public Result<Void> jobNotFound() {
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }

        /** 内部通道：Feign 靠 body.code 判结果，HTTP 必须仍是 200。 */
        @GetMapping("/internal/demo/resume-not-found")
        public Result<Void> internalResumeNotFound() {
            throw new BusinessException(ResultCode.RESUME_NOT_FOUND);
        }
    }

    private MockMvc mvc() {
        return MockMvcBuilders
                .standaloneSetup(new DemoController())
                .setControllerAdvice(new GlobalExceptionHandler(), new ResultStatusAdvice())
                .build();
    }

    // ── ① 整张映射表：code 不变、HTTP 按表 ────────────────────────────────────

    @Test
    @DisplayName("T171-1 602 密码错误 → HTTP 401（控制器 return 的那条路）")
    void passwordErrorIs401() throws Exception {
        mvc().perform(get("/api/demo/biz/602"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(602));
    }

    @Test
    @DisplayName("T171-2 整张表逐条对齐：600→404 601→409 602/603/604→401 605→409 "
            + "700→404 701→422 702→400 800→404 801→409 900→404")
    void wholeTableMapsAsDesigned() throws Exception {
        int[][] table = {
                {600, 404}, {601, 409}, {602, 401}, {603, 401}, {604, 401}, {605, 409},
                {700, 404}, {701, 422}, {702, 400},
                {800, 404}, {801, 409},
                {900, 404}
        };
        for (int[] row : table) {
            mvc().perform(get("/api/demo/biz/" + row[0]))
                    .andExpect(status().is(row[1]));
        }
    }

    @Test
    @DisplayName("T171-3 未登记的业务码（901）保持 HTTP 200 —— 渐进式，不赌未来")
    void unregisteredBusinessCodeStays200() throws Exception {
        mvc().perform(get("/api/demo/biz/901"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(901));
    }

    // ── ② BusinessException：码取自异常，文案逐字不变 ─────────────────────────

    @Test
    @DisplayName("T171-4 密码错误经 BusinessException → HTTP 401 + code=602 + 文案「密码错误」逐字一致")
    void businessExceptionPasswordError() throws Exception {
        mvc().perform(get("/api/demo/pwd-error"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(602))
                .andExpect(jsonPath("$.message").value("密码错误"));
    }

    @Test
    @DisplayName("T171-5 用户名被占用 → HTTP 409 + code=601，自定义文案「该用户名已被占用」不被改写")
    void businessExceptionUsernameTaken() throws Exception {
        mvc().perform(get("/api/demo/username-taken"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(601))
                .andExpect(jsonPath("$.message").value("该用户名已被占用"));
    }

    @Test
    @DisplayName("T171-6 简历不存在 → HTTP 404 + code=700 + 文案「简历不存在」")
    void businessExceptionResumeNotFound() throws Exception {
        mvc().perform(get("/api/demo/resume-not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(700))
                .andExpect(jsonPath("$.message").value("简历不存在"));
    }

    @Test
    @DisplayName("T171-7 职位不存在 → HTTP 404 + code=800 + 文案「职位不存在」")
    void businessExceptionJobNotFound() throws Exception {
        mvc().perform(get("/api/demo/job-not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(800))
                .andExpect(jsonPath("$.message").value("职位不存在"));
    }

    // ── ③ 两条豁免通道：/internal 与 X-SR-Feign-Call ─────────────────────────

    @Test
    @DisplayName("T171-8 /internal/** 下的 700 仍是 HTTP 200 + code=700（Feign 契约不破）")
    void internalPathStaysHttp200ForBusinessCode() throws Exception {
        mvc().perform(get("/internal/demo/resume-not-found"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(700));
    }

    @Test
    @DisplayName("T171-9 带 X-SR-Feign-Call 的对外路径，700 仍是 HTTP 200 "
            + "（backfill-jd「任务已过期」与 ResumeFeignClient 走的就是这条）")
    void feignMarkedCallStaysHttp200ForBusinessCode() throws Exception {
        mvc().perform(get("/api/demo/resume-not-found")
                        .header(ResultStatusAdvice.FEIGN_CALL_HEADER, "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(700));
    }

    @Test
    @DisplayName("T171-10 带 X-SR-Feign-Call 的 602 仍是 HTTP 200 + code=602")
    void feignMarkedCallStaysHttp200ForPasswordError() throws Exception {
        mvc().perform(get("/api/demo/pwd-error")
                        .header(ResultStatusAdvice.FEIGN_CALL_HEADER, "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(602));
    }

    // ── ④ 反例：别把 BusinessException 也当成 5xx ────────────────────────────

    @Test
    @DisplayName("T171-11 BusinessException 不会再落到 handleRuntimeException 的 code=500")
    void businessExceptionIsNot500() throws Exception {
        mvc().perform(get("/api/demo/pwd-error"))
                .andExpect(jsonPath("$.code").value(not(500)));
    }
}
