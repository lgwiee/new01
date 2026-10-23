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

    /**
     * 失败原因的机器可读码（T105），如 {@code RESUME_NOT_RECOGNIZED}；
     * 非"码化"失败（服务超时、文件损坏）为 null。
     */
    private String errorCode;

    private LocalDateTime createdAt;
}