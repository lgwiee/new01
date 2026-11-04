package com.smartrecruit.common.result;

import com.smartrecruit.common.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.BindException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T170 离线验收：HTTP 状态码与 body.code 的对齐规则。
 *
 * <p><b>为什么用 {@code standaloneSetup} 而不是 {@code @SpringBootTest}</b>：
 * 这组断言只关心"异常/返回值 → HTTP 状态"这一层映射，不需要数据库、Nacos、Redis。
 * 起整个上下文会让这条单测依赖外部环境（本项目就有服务未起时上下文起不来的情况），
 * 而它要证明的事情与那些依赖无关。
 *
 * <p><b>必须显式 {@code setControllerAdvice(...)}</b>：{@code standaloneSetup} 不会扫描包，
 * 不显式注册就既没有异常处理器、也没有 ResponseBodyAdvice，断言会以"200"全绿地假通过。
 */
class HttpStatusSemanticsT170Test {

    /** 假控制器：覆盖"控制器直接返回 body code"这一类（不经异常处理器的那条路）。 */
    @RestController
    static class DemoController {

        @GetMapping("/api/demo/ok")
        public Result<String> ok() {
            return Result.success("ok");
        }

        @GetMapping("/api/demo/guarded")
        public Result<Void> guarded() {
            return Result.error(409, "拒绝执行岗位下架扫描：候选 1610 / 在招 1958 = 82.2%，超过阈值 30%");
        }

        @GetMapping("/api/demo/limited")
        public Result<Void> limited() {
            return Result.error(429, "额度不足");
        }

        @GetMapping("/api/demo/business")
        public Result<Void> business() {
            // 业务码 7xx：不是 HTTP 语义码，本单明确不动它
            return Result.error(700, "简历不存在");
        }

        @GetMapping("/api/demo/need-param")
        public Result<String> needParam(@RequestParam("days") int days) {
            return Result.success("days=" + days);
        }

        @GetMapping("/api/demo/not-found")
        public Result<Void> throwNotFound() throws NoResourceFoundException {
            throw new NoResourceFoundException(HttpMethod.GET, "api/demo/not-found");
        }

        @PostMapping(value = "/api/demo/json", consumes = MediaType.APPLICATION_JSON_VALUE)
        public Result<String> json(@RequestBody Map<String, Object> body) {
            return Result.success("got " + body.size());
        }

        /** 内部通道：Feign 调用靠 body.code 判结果，HTTP 必须仍是 200。 */
        @PostMapping("/internal/demo/guarded")
        public Result<Void> internalGuarded() {
            return Result.error(409, "内部通道：护栏拒绝");
        }
    }

    /**
     * BindException 要绑到一个**有对应属性**的 bean 上才能挂字段错误，
     * 所以这里给一个最小 DTO（不用 Lombok：单测不依赖注解处理器）。
     */
    static class DemoForm {
        private String title;
        private String email;

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
        }

        public String getEmail() {
            return email;
        }

        public void setEmail(String email) {
            this.email = email;
        }
    }

    private MockMvc mvc() {
        return MockMvcBuilders
                .standaloneSetup(new DemoController())
                .setControllerAdvice(new GlobalExceptionHandler(), new ResultStatusAdvice())
                .build();
    }

    // ── ① 未知路径：404，而不是 500 ──────────────────────────────────────────

    @Test
    @DisplayName("T170-1 未知路径 → HTTP 404 + body.code=404")
    void unknownPathReturns404() throws Exception {
        mvc().perform(get("/api/demo/not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.message").value("接口不存在"));
    }

    // ── ② 正常路径仍然是 200 ────────────────────────────────────────────────

    @Test
    @DisplayName("T170-2 正常响应 → HTTP 200 不被改写")
    void successStays200() throws Exception {
        mvc().perform(get("/api/demo/ok"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    // ── ③ 方法不允许：405 ──────────────────────────────────────────────────

    @Test
    @DisplayName("T170-3 POST 一个只接受 GET 的端点 → HTTP 405 + body.code=405 + Allow: GET")
    void wrongMethodReturns405() throws Exception {
        mvc().perform(post("/api/demo/ok"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "GET"))
                .andExpect(jsonPath("$.code").value(405));
    }

    @Test
    @DisplayName("T170-3b PUT 一个只接受 GET 的端点 → HTTP 405")
    void wrongMethodPutReturns405() throws Exception {
        mvc().perform(put("/api/demo/ok"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value(405));
    }

    // ── ④ 硬断言：409 护栏、429 额度（控制器直接返回 body code 的那条路）──────

    @Test
    @DisplayName("T170-4 下架护栏 409（控制器 return Result.error(409)）→ HTTP 409，文案逐字不变")
    void guardIs409() throws Exception {
        mvc().perform(get("/api/demo/guarded"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.message").value(
                        "拒绝执行岗位下架扫描：候选 1610 / 在招 1958 = 82.2%，超过阈值 30%"));
    }

    @Test
    @DisplayName("T170-4b 额度超限 429 → HTTP 429")
    void quotaIs429() throws Exception {
        mvc().perform(get("/api/demo/limited"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(429));
    }

    // ── ⑤ 内部通道必须保持 200（Feign 靠 body.code 判 409/429）──────────────

    @Test
    @DisplayName("T170-5 /internal/** 的 409 仍走 HTTP 200（Feign 契约不破）")
    void internalPathStaysHttp200() throws Exception {
        mvc().perform(post("/internal/demo/guarded"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(409));
    }

    @Test
    @DisplayName("T170-5b 带 X-SR-Feign-Call 头的对外路径（backfill-jd 任务过期那条）也保持 200")
    void feignMarkedCallStaysHttp200() throws Exception {
        mvc().perform(get("/api/demo/guarded").header(ResultStatusAdvice.FEIGN_CALL_HEADER, "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(409));
    }

    // ── ⑥ 业务码 6xx–9xx：T170 时保持 200，T171 起按表翻译 ─────────────────

    /**
     * T170 原本断言"业务码 700 保持 HTTP 200"，理由是"业务码要不要改成 4xx 是另一个决策"。
     *
     * <p><b>T171 就是那个决策，本断言据此改为 404</b>（不是为了让测试变绿而放宽断言）：
     * 工单要求 700「简历不存在」对外是 404，而 body.code 必须仍是 700。
     * 这条同时断言了两件事 —— 状态变了、码没变。
     * 其余映射（602/601/605/701/702/800/801/900/未登记码/Feign 豁免）见
     * {@code HttpStatusSemanticsT171Test}。
     */
    @Test
    @DisplayName("T171（改自 T170-6）业务码 700 → HTTP 404，body.code 仍是 700")
    void businessCode700MapsTo404() throws Exception {
        mvc().perform(get("/api/demo/business"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(700))
                .andExpect(jsonPath("$.message").value("简历不存在"));
    }

    // ── ⑦ 400 家族：缺必填参数 / 类型不符 / 畸形 JSON / 415 ──────────────────

    @Test
    @DisplayName("T170-7 缺必填参数 → HTTP 400 + body.code=400")
    void missingParamIs400() throws Exception {
        mvc().perform(get("/api/demo/need-param"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("缺少必填参数：days"));
    }

    @Test
    @DisplayName("T170-7b 参数类型不符（days=abc）→ HTTP 400，消息里点出参数名")
    void typeMismatchIs400() throws Exception {
        mvc().perform(get("/api/demo/need-param").param("days", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("参数类型不正确：days，应为 int"));
    }

    @Test
    @DisplayName("T170-7c 畸形 JSON → HTTP 400，且不回显 Jackson 的原始报错")
    void malformedJsonIs400WithoutLeak() throws Exception {
        mvc().perform(post("/api/demo/json")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{bad json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("请求体格式不正确，请检查是否为合法 JSON"));
    }

    @Test
    @DisplayName("T170-7d Content-Type 不支持 → HTTP 415")
    void unsupportedMediaTypeIs415() throws Exception {
        mvc().perform(post("/api/demo/json")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("email=a"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value(415));
    }

    // ── ⑧ 参数校验失败取第一条字段错误（直接调处理器，不依赖 Bean Validation 实现）──

    @Test
    @DisplayName("T170-8 BindException → code=400，消息为第一条字段错误")
    void bindExceptionTakesFirstFieldError() {
        BindException e = new BindException(new DemoForm(), "resumeForm");
        e.rejectValue("title", "NotBlank", "不能为空");
        e.rejectValue("email", "Email", "格式不正确");

        Result<Void> r = new GlobalExceptionHandler().handleBindException(e);

        assertThat(r.getCode()).isEqualTo(400);
        assertThat(r.getMessage()).startsWith("参数校验失败：");
        assertThat(r.getMessage()).contains("不能为空");
    }
}
