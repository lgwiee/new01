package com.smartrecruit.match.dto;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class MatchRequest {

    private Long userId;
    private Long resumeId;
    private Long jobId;
}
