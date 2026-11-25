package com.smartrecruit.user.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.audit.aspect.AdminAuditAspect;
import com.smartrecruit.common.audit.entity.AdminAuditLog;
import com.smartrecruit.common.audit.mapper.AdminAuditMapper;
import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.user.dto.UserStatusRequest;
import com.smartrecruit.user.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class UserStatusAuditTest {

    private final AdminAuditMapper auditMapper = mock(AdminAuditMapper.class);
    private final UserService userService = mock(UserService.class);
    private final UserStatusRequest request = new UserStatusRequest();
    private UserController controller;

    @BeforeEach
    void setUp() {
        JwtUtils.init("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", null);
        MockHttpServletRequest http = new MockHttpServletRequest("PUT", "/api/user/31/blacklist");
        http.addHeader(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + JwtUtils.generateToken(1L, "fixture-admin", "1"));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(http));
        AspectJProxyFactory factory = new AspectJProxyFactory(new UserController(userService, null));
        factory.addAspect(new AdminAuditAspect(auditMapper, new ObjectMapper()));
        controller = factory.getProxy();
        request.setStatus(0);
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void directOrForwardedUpdateUsesOneAuditedHandler() {
        controller.updateBlacklist(31L, request);

        verify(userService).updateStatus(31L, 0);
        AdminAuditLog event = audit();
        assertThat(event.getAction()).isEqualTo("USER_STATUS_UPDATE");
        assertThat(event.getTargetId()).isEqualTo("31");
        assertThat(event.getOperatorId()).isEqualTo(1L);
        assertThat(event.getResult()).isEqualTo("SUCCESS");
    }

    @Test
    void deniedUpdateRecordsFailure() {
        doThrow(new BusinessException(ResultCode.USER_NOT_FOUND)).when(userService).updateStatus(31L, 0);

        assertThatThrownBy(() -> controller.updateBlacklist(31L, request)).isInstanceOf(BusinessException.class);

        AdminAuditLog event = audit();
        assertThat(event.getResult()).isEqualTo("FAIL");
        assertThat(event.getErrorMsg()).contains("用户不存在");
    }

    private AdminAuditLog audit() {
        ArgumentCaptor<AdminAuditLog> event = ArgumentCaptor.forClass(AdminAuditLog.class);
        verify(auditMapper).insert(event.capture());
        return event.getValue();
    }
}
