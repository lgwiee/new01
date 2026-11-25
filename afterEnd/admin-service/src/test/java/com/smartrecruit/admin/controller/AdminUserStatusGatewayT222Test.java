package com.smartrecruit.admin.controller;

import com.smartrecruit.admin.client.UserFeignClient;
import com.smartrecruit.admin.dto.UserStatusRequest;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdminUserStatusGatewayT222Test {

    private static final long USER_ID = 31L;
    private final UserFeignClient userClient = mock(UserFeignClient.class);
    private final AdminController controller = new AdminController(null, null, null, userClient);

    @Test
    void forwardsMissingUser() {
        UserStatusRequest request = request(0);
        when(userClient.updateStatus(USER_ID, request)).thenReturn(Result.error(600, "用户不存在"));

        Result<Void> result = controller.updateUserStatus(USER_ID, request);

        assertThat(result.getCode()).isEqualTo(600);
        assertThat(result.getMessage()).isEqualTo("用户不存在");
    }

    @Test
    void forwardsDownstreamValidationError() {
        UserStatusRequest request = request(9);
        when(userClient.updateStatus(USER_ID, request)).thenReturn(Result.error(400, "用户状态只能是 0 或 1"));

        assertThat(controller.updateUserStatus(USER_ID, request).getCode()).isEqualTo(400);
    }

    @Test
    void returnsSuccessOnlyWhenUserServiceConfirmsIt() {
        UserStatusRequest request = request(1);
        assertThat(controller.updateUserStatus(USER_ID, request).getCode())
                .isEqualTo(ResultCode.SERVICE_UNAVAILABLE.getCode());

        when(userClient.updateStatus(USER_ID, request)).thenReturn(Result.success());
        assertThat(controller.updateUserStatus(USER_ID, request).getCode()).isEqualTo(200);
    }

    private static UserStatusRequest request(int status) {
        UserStatusRequest request = new UserStatusRequest();
        request.setStatus(status);
        return request;
    }
}
