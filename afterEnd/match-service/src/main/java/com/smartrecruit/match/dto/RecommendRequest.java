package com.smartrecruit.match.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 批量推荐入参。
 *
 * <p>前端 {@code api/match.js} 的 getRecommend 传 userId + resumeId + perSourceLimit(20)，
 * limit / minScore 不传时分别取默认值 20 和 0（T90 起分源限额由前端显式指定）。
 */
@Data
public class RecommendRequest {

    private Long userId;

    private Long resumeId;

    /** 返回条数上限。为空或非正数时取默认值 20，防止前端一句不留神把 43 条全拉回来。 */
    private Integer limit;

    /** 最低分过滤。为空时按 0 处理，即不过滤。 */
    private BigDecimal minScore;

    /**
     * 每个来源平台（boss / zhilian / liepin）各取前 N 条（组内按分数降序）后合并返回。
     *
     * <p>T90 背景：全局前 20 会被强势来源挤满（智联经常 0 条），页面上
     * 「智联 0」的 tab 一直是空的。分源限额让每个平台都能露出自己的头部岗位。
     *
     * <p><b>默认 0 / null = 完全旧行为（全局按分数取前 {@code limit} 条），
     * 评测口径（RecallEvaluator 的 productionTopK）必须且只能走这个默认值</b> ——
     * 分源取数改变了返回集合，任何评测带上有它，@K 指标就不再可比。
     * 大于 0 时最终返回条数 ≤ 来源数 × N，此时不再套全局 limit 截断
     * （套了就会把弱势来源重新挤掉，等于白做）；「全部视图取前 20」
     * 由前端在合并结果上自己切。
     */
    private Integer perSourceLimit;
}
