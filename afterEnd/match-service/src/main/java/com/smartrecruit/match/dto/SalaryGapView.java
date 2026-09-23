package com.smartrecruit.match.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 薪资差距的结构化结论（T60 / E5）。
 *
 * <h3>它是什么、不是什么</h3>
 * 薪资<b>早就参与五维打分</b>（{@code MatchScoreConstants.MAX_SALARY = 20}，
 * 打分实现在 {@code MatchScoringEngine.scoreSalary()}）。本类<b>不算新分数</b>，
 * 它只把引擎<b>已经算出来的那个判断</b>翻译成前端能直接画、也能被机器断言的结构。
 *
 * <h3>最要紧的一条：不许把"中性"当成"匹配好"</h3>
 * {@code scoreSalary()} 在"岗位或期望薪资解析不出区间"时走<b>中性（满分）</b>分支，
 * 理由是"信息不足时不惩罚"，<b>不是</b>"这两边薪资很合适"。
 * 所以这里除了 {@link #direction} = {@code INSUFFICIENT_DATA}，还额外给一个显式布尔
 * {@link #neutralDueToIncompleteData} —— 前端拿它决定显示"信息不完整，按中性处理"，
 * 而不是显示"薪资匹配良好"。这两个字段缺一个，页面就会把数据缺口说成优点。
 *
 * <h3>单位</h3>
 * 所有金额字段统一折算成 <b>K/月</b>（与 {@code parseSalaryRange} 一致：
 * 日薪按 21.5 个工作日折月、"万"按 ×10 折 K），见 {@link #unit}。
 */
@Data
public class SalaryGapView {

    /** 金额单位。写进响应里，免得前端猜。 */
    private String unit = "K/月";

    // ---------- 原始文本（给页面直接展示，也用于核对"我算的是不是这一条"） ----------

    /** 岗位薪资原文，如 {@code 9-10K} / {@code 150-200元/天}；库里为空时为 null。 */
    private String jobSalaryText;

    /** 简历期望薪资原文，如 {@code 15-30K}。 */
    private String expectedSalaryText;

    // ---------- 解析后的区间（单位 K/月）----------

    /** 岗位区间下限；解析不出时为 null。 */
    private BigDecimal jobLow;

    /** 岗位区间上限；解析不出时为 null。 */
    private BigDecimal jobHigh;

    /** 期望区间下限；解析不出时为 null。 */
    private BigDecimal expectLow;

    /** 期望区间上限；解析不出时为 null。 */
    private BigDecimal expectHigh;

    // ---------- 结论 ----------

    /**
     * 差距方向。取值只有这四个：
     * <ul>
     *   <li>{@code JOB_BELOW_EXPECTATION} —— 岗位上限够不到期望下限，<b>有缺口</b>，
     *       打分按 {@code 20 × jobHigh / expectLow} 递减；</li>
     *   <li>{@code JOB_ABOVE_EXPECTATION} —— 岗位下限高于期望上限，岗位整体给得比期望多；</li>
     *   <li>{@code NO_CONFLICT} —— 岗位上限 ≥ 期望下限，不冲突，满分；</li>
     *   <li>{@code INSUFFICIENT_DATA} —— 至少一侧解析不出区间，打分走了中性满分。</li>
     * </ul>
     */
    private String direction;

    /** {@link #direction} 的中文标签，前端可直接显示。 */
    private String directionLabel;

    /**
     * 差距幅度（K/月，正数）。
     *
     * <ul>
     *   <li>{@code JOB_BELOW_EXPECTATION}：期望下限 − 岗位上限（要补多少才够）；</li>
     *   <li>{@code JOB_ABOVE_EXPECTATION}：岗位下限 − 期望上限（高出多少）；</li>
     *   <li>{@code NO_CONFLICT}：0；</li>
     *   <li>{@code INSUFFICIENT_DATA}：<b>null</b> —— 一边都没有数字，不猜。</li>
     * </ul>
     */
    private BigDecimal gapAmount;

    /**
     * 本次满分是不是"因为信息不全才给的"。
     *
     * <p>只有 {@code INSUFFICIENT_DATA} 时为 true。前端看到它就<b>必须</b>
     * 显示"信息不完整、按中性处理"，不允许显示成"薪资很匹配"。
     */
    private boolean neutralDueToIncompleteData;

    /** 一句人话判定，含用了哪两个数字，便于一眼核对。 */
    private String note;

    // ============================ 方向常量 ============================

    public static final String JOB_BELOW_EXPECTATION = "JOB_BELOW_EXPECTATION";
    public static final String JOB_ABOVE_EXPECTATION = "JOB_ABOVE_EXPECTATION";
    public static final String NO_CONFLICT = "NO_CONFLICT";
    public static final String INSUFFICIENT_DATA = "INSUFFICIENT_DATA";
}
