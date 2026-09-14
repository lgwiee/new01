package com.smartrecruit.admin.dto;

import lombok.Data;

/**
 * 用户状态变更请求体，用于转发给 user-service。
 * 前端调用 PUT /api/admin/users/{id}，body 为 {"status": 0或1}。
 */
@Data
public class UserStatusRequest {

    /** 1=正常, 0=禁用（拉黑） */
    private Integer status;
}
