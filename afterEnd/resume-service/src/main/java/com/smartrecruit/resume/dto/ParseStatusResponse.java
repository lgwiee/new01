package com.smartrecruit.resume.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class ParseStatusResponse {

    private Long resumeId;
    private Integer status;
    private String statusText;
    private String result;
    private String errorMessage;
    private LocalDateTime createdAt;
}