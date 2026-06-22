package com.smartrecruit.user.dto;

import lombok.Data;

@Data
public class UserInfoResponse {

    private Long id;
    private String username;
    private String email;
    private Integer role;
    private String avatarUrl;
}