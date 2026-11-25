package com.smartrecruit.common.audit.aspect;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.audit.annotation.AuditAction;
import com.smartrecruit.common.audit.entity.AdminAuditLog;
import com.smartrecruit.common.audit.mapper.AdminAuditMapper;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.utils.JwtUtils;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;

/**
 * T217：审计切面的四件事 —— 解析操作者、写目标 id、脱敏参数、失败不挡业务。
 *
 * <p>不启 Spring 上下文（那会牵扯 Nacos / 数据源），直接把切面的
 * {@code @Around} 当普通方法调，joinPoint 用 Mockito 造 —— 这样断言的是切面自身行为，
 * 而不是容器配置。三服务的注解覆盖由各自的 T217 测试静态断言。
 */
@ExtendWith(MockitoExtension.class)
class AdminAuditAspectT217Test {

    @Mock
    private AdminAuditMapper mapper;
    @Mock
    private ProceedingJoinPoint joinPoint;
    @Mock
    private MethodSignature signature;

    private AdminAuditAspect aspect;

    @BeforeAll
    static void initJwt() {
        // JwtUtils 拒绝无密钥运行；测试里注入一把 ≥32 字节的测试密钥（不是生产密钥）
        JwtUtils.init("t217-test-only-secret-key-0123456789abcdef", null);
    }

    @AfterEach
    void clearContext() {
        RequestContextHolder.resetRequestAttributes();
    }

    private void setUpRequest() {
        String token = JwtUtils.generateToken(42L, "admin-dsh", "1");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + token);
        request.addHeader("X-Forwarded-For", "10.1.1.1, 10.2.2.2");
        request.setRemoteAddr("127.0.0.1");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        aspect = new AdminAuditAspect(mapper, new ObjectMapper());
    }

    private Method method() throws Exception {
        return Fixture.class.getMethod("handle", Long.class, Map.class, String.class);
    }

    private void stubJoinPoint(Method method, Object[] args) {
        given(joinPoint.getSignature()).willReturn(signature);
        given(signature.getMethod()).willReturn(method);
        given(joinPoint.getArgs()).willReturn(args);
    }

    private AdminAuditLog captured() {
        ArgumentCaptor<AdminAuditLog> captor = ArgumentCaptor.forClass(AdminAuditLog.class);
        verify(mapper).insert(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("业务成功：operator 从 token 解析、target_id 取 @PathVariable、ip 取 XFF 首段")
    void successWritesIdentityTargetAndIp() throws Throwable {
        setUpRequest();
        Method method = method();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("note", "测试");
        Object[] args = new Object[]{99L, body, "Bearer raw-token-should-not-be-stored"};

        stubJoinPoint(method, args);
        given(joinPoint.proceed()).willReturn(Result.success());

        Object returned = aspect.around(joinPoint, method.getAnnotation(AuditAction.class));

        assertThat(returned).isInstanceOf(Result.class);
        AdminAuditLog log = captured();
        assertThat(log.getOperatorId()).isEqualTo(42L);
        assertThat(log.getOperatorName()).isEqualTo("admin-dsh");
        assertThat(log.getAction()).isEqualTo("TEST_ACTION");
        assertThat(log.getLevel()).isEqualTo("D");
        assertThat(log.getTargetType()).isEqualTo("JOB");
        assertThat(log.getTargetId()).isEqualTo("99");
        assertThat(log.getIp()).isEqualTo("10.1.1.1");
        assertThat(log.getResult()).isEqualTo("SUCCESS");
        assertThat(log.getErrorMsg()).isNull();
    }

    @Test
    @DisplayName("params 脱敏：password/token/email/Authorization 不落库，手机号打码，嵌套也处理")
    void paramsAreMasked() throws Throwable {
        setUpRequest();
        Method method = method();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("password", "p@ssw0rd");
        body.put("accessToken", "secret-token");
        body.put("email", "dsh@example.com");
        body.put("phone", "13812340000");
        body.put("note", "联系人 13912345678");
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("mobile", "13712340000");
        nested.put("reason", "ok");
        body.put("nested", nested);
        Object[] args = new Object[]{7L, body, "raw-token"};

        stubJoinPoint(method, args);
        given(joinPoint.proceed()).willReturn(Result.success());

        aspect.around(joinPoint, method.getAnnotation(AuditAction.class));

        String params = captured().getParams();
        assertThat(params).doesNotContain("p@ssw0rd", "secret-token", "dsh@example.com", "raw-token");
        assertThat(params).doesNotContain("password", "accessToken", "email", "authorization");
        assertThat(params).contains("138****0000", "139****5678", "137****0000");
        assertThat(params).contains("联系人", "ok");
    }

    @Test
    @DisplayName("业务返回错误码：审计记 FAIL 且带 error_msg")
    void businessErrorIsRecordedAsFail() throws Throwable {
        setUpRequest();
        Method method = method();
        stubJoinPoint(method, new Object[]{5L, Map.of(), "t"});
        given(joinPoint.proceed()).willReturn(Result.error(404, "标注记录不存在"));

        aspect.around(joinPoint, method.getAnnotation(AuditAction.class));

        AdminAuditLog log = captured();
        assertThat(log.getResult()).isEqualTo("FAIL");
        assertThat(log.getErrorMsg()).contains("404", "标注记录不存在");
    }

    @Test
    @DisplayName("业务抛异常：审计仍写入 FAIL，异常原样抛给业务层")
    void thrownBusinessExceptionIsRecordedThenRethrown() throws Throwable {
        setUpRequest();
        Method method = method();
        stubJoinPoint(method, new Object[]{5L, Map.of(), "t"});
        given(joinPoint.proceed()).willThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> aspect.around(joinPoint, method.getAnnotation(AuditAction.class)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");

        AdminAuditLog log = captured();
        assertThat(log.getResult()).isEqualTo("FAIL");
        assertThat(log.getErrorMsg()).contains("IllegalStateException", "boom");
    }

    @Test
    @DisplayName("非 2xx 的 ResponseEntity（如 409 护栏拒绝）记 FAIL")
    void nonSuccessHttpStatusIsRecordedAsFail() throws Throwable {
        setUpRequest();
        Method method = method();
        stubJoinPoint(method, new Object[]{5L, Map.of(), "t"});
        given(joinPoint.proceed()).willReturn(ResponseEntity.status(409)
                .body(Result.error(409, "超过阈值")));

        aspect.around(joinPoint, method.getAnnotation(AuditAction.class));

        assertThat(captured().getResult()).isEqualTo("FAIL");
        assertThat(captured().getErrorMsg()).isEqualTo("HTTP 409");
    }

    @Test
    @DisplayName("硬要求：审计 mapper 抛异常时业务照常返回成功，异常不外泄")
    void auditFailureNeverBreaksBusiness() throws Throwable {
        setUpRequest();
        Method method = method();
        stubJoinPoint(method, new Object[]{5L, Map.of(), "t"});
        given(joinPoint.proceed()).willReturn(Result.success());
        willThrow(new RuntimeException("audit db down")).given(mapper).insert(any(AdminAuditLog.class));

        Object returned = aspect.around(joinPoint, method.getAnnotation(AuditAction.class));

        assertThat(returned).isInstanceOf(Result.class);
        assertThat(((Result<?>) returned).getCode()).isEqualTo(200);
        verify(mapper).insert(any(AdminAuditLog.class));
    }

    @Test
    @DisplayName("真 AOP 代理：@AuditAction 被切面拦截，业务返回不变且确实写了一条审计")
    void aspectWeavesThroughSpringProxy() {
        setUpRequest();
        AspectJProxyFactory factory = new AspectJProxyFactory(new Fixture());
        factory.addAspect(aspect);
        Fixture proxy = factory.getProxy();

        Result<Void> returned = proxy.handle(11L, Map.of("note", "proxy"), "raw-token");

        assertThat(returned.getCode()).isEqualTo(200);
        AdminAuditLog log = captured();
        assertThat(log.getAction()).isEqualTo("TEST_ACTION");
        assertThat(log.getTargetId()).isEqualTo("11");
        assertThat(log.getResult()).isEqualTo("SUCCESS");
    }

    // ==================== T223 ③：按业务结果判定 ====================

    @Test
    @DisplayName("T223 ③-场景1 正常返回且 business 成功：记 SUCCESS")
    void normalReturnWithBusinessSuccessIsSuccess() throws Throwable {
        setUpRequest();
        Method method = method();
        stubJoinPoint(method, new Object[]{5L, Map.of(), "t"});
        given(joinPoint.proceed()).willReturn(Result.success(Map.of("status", "SENT")));

        aspect.around(joinPoint, method.getAnnotation(AuditAction.class));

        AdminAuditLog log = captured();
        assertThat(log.getResult()).isEqualTo("SUCCESS");
        assertThat(log.getErrorMsg()).isNull();
    }

    @Test
    @DisplayName("T223 ③-场景2 正常返回但 data.status=FAILED（POJO 形态）：记 FAIL")
    void normalReturnWithFailedStatusIsFail() throws Throwable {
        setUpRequest();
        Method method = method();
        stubJoinPoint(method, new Object[]{5L, Map.of(), "t"});
        // 与 APPLY_SEND 的真实返回同形：Result.success(view)，view.status=FAILED
        given(joinPoint.proceed()).willReturn(Result.success(new StatusView("FAILED")));

        aspect.around(joinPoint, method.getAnnotation(AuditAction.class));

        AdminAuditLog log = captured();
        assertThat(log.getResult()).isEqualTo("FAIL");
        assertThat(log.getErrorMsg()).contains("FAILED").contains("业务失败但未抛异常");
    }

    @Test
    @DisplayName("T223 ③-场景3 业务抛异常：仍记 FAIL，异常原样抛回")
    void thrownIsStillFail() throws Throwable {
        setUpRequest();
        Method method = method();
        stubJoinPoint(method, new Object[]{5L, Map.of(), "t"});
        given(joinPoint.proceed()).willThrow(new IllegalArgumentException("采集端不可用"));

        assertThatThrownBy(() -> aspect.around(joinPoint, method.getAnnotation(AuditAction.class)))
                .isInstanceOf(IllegalArgumentException.class);

        AdminAuditLog log = captured();
        assertThat(log.getResult()).isEqualTo("FAIL");
        assertThat(log.getErrorMsg()).contains("IllegalArgumentException", "采集端不可用");
    }

    @Test
    @DisplayName("T223 ③-补充 Map 形态的 FAILED 也认；消息取返回体 message")
    void mapBodyWithFailedStatusIsFail() throws Throwable {
        setUpRequest();
        Method method = method();
        stubJoinPoint(method, new Object[]{5L, Map.of(), "t"});
        given(joinPoint.proceed()).willReturn(new Result<>(200, "发送失败", Map.of("status", "FAILED")));

        aspect.around(joinPoint, method.getAnnotation(AuditAction.class));

        AdminAuditLog log = captured();
        assertThat(log.getResult()).isEqualTo("FAIL");
        assertThat(log.getErrorMsg()).contains("FAILED", "发送失败");
    }

    @Test
    @DisplayName("T223 ③-反例 其它业务状态（APPROVED/DISABLED/非字符串）不算失败")
    void nonFailedStatusStaysSuccess() throws Throwable {
        setUpRequest();
        Method method = method();

        stubJoinPoint(method, new Object[]{5L, Map.of(), "t"});
        given(joinPoint.proceed()).willReturn(Result.success(Map.of("status", "APPROVED")));
        aspect.around(joinPoint, method.getAnnotation(AuditAction.class));
        assertThat(captured().getResult()).isEqualTo("SUCCESS");
    }

    /** 与 ApplyQueueView 同形的返回体替身：业务状态放在 {@code getStatus()} 里（T223 ③）。 */
    static class StatusView {
        private final String status;

        StatusView(String status) {
            this.status = status;
        }

        public String getStatus() {
            return status;
        }
    }

    /** 只用来提供方法签名与注解，不真的执行业务逻辑（proceed 由 Mockito 控制）。 */
    static class Fixture {
        @AuditAction(action = "TEST_ACTION", level = "D", target = "JOB", targetIdParam = "jobId")
        public Result<Void> handle(@PathVariable("jobId") Long jobId,
                                   @RequestBody Map<String, Object> body,
                                   @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                   String authorization) {
            return Result.success();
        }
    }
}
