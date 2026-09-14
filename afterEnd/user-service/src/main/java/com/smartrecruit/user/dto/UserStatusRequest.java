package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * 用户状态变更请求体（拉黑 / 恢复）。
 * 前端调用 PUT /api/user/{id}/blacklist，body 为 {"status": 0或1}。
 */
@Data
public class UserStatusRequest {

    /** 1=正常, 0=禁用（拉黑） */
    private Integer status;
}
