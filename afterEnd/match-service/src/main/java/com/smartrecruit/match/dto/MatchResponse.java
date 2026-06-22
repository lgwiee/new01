package com.smartrecruit.match.dto;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class MatchResponse {

    private Long id;
    private Long userId;
    private Long resumeId;
    private Long jobId;
    private BigDecimal matchScore;
    private String scoreDetail;
    private Integer isFavorite;
    private Integer isIgnored;
}
