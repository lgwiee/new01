package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * 修改密码入参。对应前端 {@code POST /api/user/changepwd}。
 *
 * <p>字段名 oldPassword / newPassword 与 {@code Profile.vue} 里
 * changePassword({ oldPassword, newPassword }) 的传参保持一致。
 */
@Data
public class ChangePasswordRequest {

    private String oldPassword;

    private String newPassword;
}
