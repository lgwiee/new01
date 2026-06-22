package com.smartrecruit.match.feign.dto;

import lombok.Data;

@Data
public class ResumeDTO {

    private Long id;
    private Long userId;
    private String fullName;
    private String email;
    private String phone;
    private String summary;
    private String expectedCity;
    private String expectedSalary;
}
