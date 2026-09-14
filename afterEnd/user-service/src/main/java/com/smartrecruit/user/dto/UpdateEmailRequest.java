package com.smartrecruit.user.dto;

import lombok.Data;

/** 修改邮箱入参。对应前端 {@code PUT /api/user/email}，body 形如 {"email":"a@b.com"}。 */
@Data
public class UpdateEmailRequest {

    private String email;
}
