package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * 校验密码入参。对应前端 {@code POST /api/user/verify-password}。
 *
 * <p>前端在"点击修改邮箱/用户名"时先弹这个验证框，验证通过才允许进入编辑弹窗。
 */
@Data
public class VerifyPasswordRequest {

    private String password;
}
