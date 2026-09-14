package com.smartrecruit.user.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class UserInfoResponse {

    private Long id;
    private String username;
    private String email;
    private Integer role;
    private String avatarUrl;

    /**
     * 状态：1=正常, 0=禁用（拉黑）。
     * 管理端求职者列表靠它渲染"已拉黑/正常"标签，之前漏了这个字段，
     * 前端拿到 undefined 就恒显示"正常"。
     */
    private Integer status;

    /**
     * 注册时间。管理端列表要显示，之前同样没带出来，前端只能显示 "-"。
     */
    private LocalDateTime createdAt;
}
