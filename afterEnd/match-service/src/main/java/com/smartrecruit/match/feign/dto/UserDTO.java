package com.smartrecruit.match.feign.dto;

import lombok.Data;

@Data
public class UserDTO {

    private Long id;
    private String username;
    private String email;
    private String phone;
    private String avatarUrl;
    private Integer role;
    private Integer status;
}
