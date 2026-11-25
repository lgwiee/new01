package com.smartrecruit.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.admin.client.JobFeignClient;
import com.smartrecruit.admin.client.ResumeFeignClient;
import com.smartrecruit.admin.client.UserFeignClient;
import com.smartrecruit.admin.dto.UserStatusRequest;
import com.smartrecruit.admin.service.CrawlTaskService;
import com.smartrecruit.common.audit.aspect.AdminAuditAspect;
import com.smartrecruit.common.audit.entity.AdminAuditLog;
import com.smartrecruit.common.audit.mapper.AdminAuditMapper;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.utils.JwtUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T222 ③：改用户状态的<b>带审计入口</b>必须如实反映下游结果。
 *
 * <p>改前的两处失真：
 * <ul>
 *   <li>{@code userFeignClient.updateStatus(...)} 的返回值被<b>直接丢掉</b>，方法恒回
 *       {@code Result.success()} —— 目标用户不存在时页面显示"操作成功"，
 *       库里什么都没变（user-service 回的是 600「用户不存在」）；</li>
 *   <li>审计切面按<b>方法返回值</b>判成败，恒 200 就意味着<b>每次失败都记 SUCCESS</b>。</li>
 * </ul>
 *
 * <p>这里用 {@link AspectJProxyFactory} 把真实的 {@link AdminAuditAspect} 套在真实的
 * {@link AdminController} 上（只有 Feign 客户端和审计表是桩），所以断言的是
 * "控制器返回值 + 审计行"两件事的组合 —— 那正是工单要求的"失败要 FAIL + error_msg"。
 */
@ExtendWith(MockitoExtension.class)
class AdminUserStatusAuditT222Test {

    private static final String TEST_SECRET =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final Long ADMIN_ID = 1L;
    private static final Long TARGET_ID = 31L;

    @Mock private CrawlTaskService crawlTaskService;
    @Mock private JobFeignClient jobFeignClient;
    @Mock private ResumeFeignClient resumeFeignClient;
    @Mock private UserFeignClient userFeignClient;
    @Mock private AdminAuditMapper auditMapper;

    private AdminController auditedController;

    @BeforeAll
    static void initJwt() {
        JwtUtils.init(TEST_SECRET, null);
    }

    @BeforeEach
    void setUp() {
        AdminController controller = new AdminController(
                crawlTaskService, jobFeignClient, resumeFeignClient, userFeignClient);
        AspectJProxyFactory factory = new AspectJProxyFactory(controller);
        factory.addAspect(new AdminAuditAspect(auditMapper, new ObjectMapper()));
        auditedController = factory.getProxy();

        // 审计切面要从 Authorization 里解析操作者，这里给一枚管理员令牌（50 行外的细节，不验证）
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/admin/users/" + TARGET_ID);
        request.addHeader(JwtUtils.HEADER_NAME,
                JwtUtils.TOKEN_PREFIX + JwtUtils.generateToken(ADMIN_ID, "admin-dsh", "1"));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    private UserStatusRequest statusRequest(int status) {
        UserStatusRequest request = new UserStatusRequest();
        request.setStatus(status);
        return request;
    }

    private AdminAuditLog capturedAudit() {
        ArgumentCaptor<AdminAuditLog> captor = ArgumentCaptor.forClass(AdminAuditLog.class);
        verify(auditMapper).insert(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("目标用户不存在（下游 600）→ 上游回 600（HTTP 404），审计 result=FAIL 且带 error_msg")
    void missingUserFailsAndIsAuditedAsFail() {
        when(userFeignClient.updateStatus(any(), any()))
                .thenReturn(Result.error(600, "用户不存在"));

        Result<Void> result = auditedController.updateUserStatus(TARGET_ID, statusRequest(0));

        // 600 在 ResultStatusAdvice 里登记为 404，所以调用方拿到的是"资源不存在"而不是"操作成功"
        assertThat(result.getCode()).isEqualTo(600);
        assertThat(result.getMessage()).isEqualTo("用户不存在");

        AdminAuditLog audit = capturedAudit();
        assertThat(audit.getAction()).isEqualTo("USER_STATUS_UPDATE");
        assertThat(audit.getTargetId()).isEqualTo(String.valueOf(TARGET_ID));
        assertThat(audit.getOperatorId()).isEqualTo(ADMIN_ID);
        assertThat(audit.getResult()).isEqualTo("FAIL");
        assertThat(audit.getErrorMsg()).contains("600").contains("用户不存在");
    }

    @Test
    @DisplayName("下游业务拒绝（400 参数不合法）→ 上游回 400，审计 FAIL + error_msg")
    void downstreamRejectionIsPropagatedAndAudited() {
        when(userFeignClient.updateStatus(any(), any()))
                .thenReturn(Result.error(400, "用户状态只能是 0（禁用）或 1（正常）"));

        Result<Void> result = auditedController.updateUserStatus(TARGET_ID, statusRequest(9));

        assertThat(result.getCode()).isEqualTo(400);
        AdminAuditLog audit = capturedAudit();
        assertThat(audit.getResult()).isEqualTo("FAIL");
        assertThat(audit.getErrorMsg()).contains("用户状态只能是");
    }

    @Test
    @DisplayName("下游成功 → 上游 200，审计 result=SUCCESS（只有真正成功才记成功）")
    void successIsAuditedAsSuccess() {
        when(userFeignClient.updateStatus(any(), any())).thenReturn(Result.success());

        Result<Void> result = auditedController.updateUserStatus(TARGET_ID, statusRequest(1));

        assertThat(result.getCode()).isEqualTo(200);
        AdminAuditLog audit = capturedAudit();
        assertThat(audit.getResult()).isEqualTo("SUCCESS");
        assertThat(audit.getErrorMsg()).isNull();
    }
}
