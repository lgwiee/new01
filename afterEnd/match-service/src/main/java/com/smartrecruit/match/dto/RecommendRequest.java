package com.smartrecruit.match.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 批量推荐入参。
 *
 * <p>前端 {@code api/match.js} 的 getRecommend(userId, resumeId) 只传 userId + resumeId，
 * limit / minScore 是给后续（P1 之后的分页与阈值过滤）预留的可选参数，
 * 不传时分别取默认值 20 和 0。
 */
@Data
public class RecommendRequest {

    private Long userId;

    private Long resumeId;

    /** 返回条数上限。为空或非正数时取默认值 20，防止前端一句不留神把 43 条全拉回来。 */
    private Integer limit;

    /** 最低分过滤。为空时按 0 处理，即不过滤。 */
    private BigDecimal minScore;
}
