package com.smartrecruit.user.dto;

import lombok.Data;

/** 修改用户名入参。对应前端 {@code PUT /api/user/username}，body 形如 {"username":"xxx"}。 */
@Data
public class UpdateUsernameRequest {

    private String username;
}
