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

    /**
     * 匹配档位，A–E（见 {@code MatchScoreConstants}）。
     *
     * <p>需求书第 4.1 节铁律 A 要求"对外必须同时给五档"，所以档位不能只藏在
     * {@code scoreDetail} 的 JSON 字符串里——前端直接读 {@code data.band} 就能用，
     * 不必再解析一层 JSON。
     */
    private String band;

    /** 档位中文文案，如"强烈推荐"/"推荐"。 */
    private String bandLabel;

    private String scoreDetail;
    private Integer isFavorite;
    private Integer isIgnored;
}
