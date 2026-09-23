package com.smartrecruit.match.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code POST /api/match/explain} 的响应体（T16/P2）。
 *
 * <h3>为什么把"规则结果"也一起返回</h3>
 * AI 不可用（免费额度用完 / 没填 Key / 上游挂了）时，本接口<b>不能报错、不能白屏</b>，
 * 而是给 {@code aiAvailable=false} + 原因，同时把它算出来的规则匹配结论
 * （分数、档位、缺口、亮点）原样带上，前端仍然有内容可展示——
 * 这就是需求书 5.3 第 4 条说的"规则匹配结果照常返回"。
 */
@Data
public class MatchExplainResponse {

    // ---------- AI 通道状态 ----------

    /** 本次是否有可用的 AI 通道。false 时页面应给温和提示，而不是报错。 */
    private boolean aiAvailable;

    /** 本次是否消耗了平台的一次免费额度（前端据此提示"这是一次免费体验"）。 */
    private boolean usedFreeTrial;

    /** 通道来源：{@code own_key} / {@code free_trial} / {@code none}。 */
    private String source;

    /** 不可用或失败的原因（人类可读）。 */
    private String reason;

    /** 实际使用的模型名。 */
    private String model;

    /** 上游 HTTP 状态码，0 = 没拿到响应。 */
    private Integer httpStatus;

    /** 本接口总耗时（毫秒），含规则计算与 AI 调用。 */
    private Long elapsedMs;

    // ---------- AI 生成的三段文案 ----------

    /** 匹配理由。 */
    private String matchReason;

    /** 面试准备建议。 */
    private List<String> interviewTips = new ArrayList<>();

    /** 简历改进建议。 */
    private List<String> resumeAdvice = new ArrayList<>();

    /** AI 返回的原文（结构化解析失败时前端可原样展示，不至于一个字都看不到）。 */
    private String rawText;

    /**
     * 上面三段文案是<b>谁写的</b>：{@code "ai"} = 模型输出，{@code "rule"} = 规则内核生成（T46）。
     *
     * <p><b>它不等于 {@link #aiAvailable}</b>。{@code aiAvailable} 继续表示"本次 AI 通道是否真的可用"，
     * AI 不可用时它<b>仍然是 false</b> —— 不为了让页面有内容就把它改成 true，那是骗人。
     * 两个字段合起来才说得清楚一件事：AI 这次没用上（{@code aiAvailable=false}），
     * 但你看到的这段文案是规则算出来的（{@code adviceSource="rule"}），不是模型编的。
     *
     * <p>理论上存在第三种组合：AI 通道可用、模型也回了话，但返回的不是合法 JSON，
     * 三段解析出来是空的 —— 此时 {@code aiAvailable=true} 而 {@code adviceSource="rule"}。
     * 这不是矛盾，它准确描述了两件事：通道是通的，但页面上这段文字是规则给的。
     */
    private String adviceSource;

    // ---------- 规则匹配结果（P1 的产物，AI 不可用时同样返回） ----------

    private BigDecimal matchScore;

    private String band;

    private String bandLabel;

    /** 缺失技能（只含技能名）。 */
    private List<String> gaps = new ArrayList<>();

    /** 人类可读的缺口说明（含学历/经验不足）。 */
    private List<String> gapNotes = new ArrayList<>();

    /** 亮点。 */
    private List<String> highlights = new ArrayList<>();

    /**
     * 薪资差距的结构化结论（T60 / E5）。
     *
     * <p>薪资一直参与五维打分（满分 20），但此前只有 {@code gapNotes} 里的一句散文本。
     * 这里把同一个判断做成字段，前端才能画出"岗位区间 / 期望区间 / 差距方向 / 差距幅度"。
     *
     * <p><b>读它时必须先看 {@code neutralDueToIncompleteData}</b>：为 true 表示本次满分
     * 来自"薪资信息不完整 → 按中性处理"，<b>不是</b>"薪资很匹配"。把它当成正面的匹配结论来展示，
     * 就是把数据缺口说成优点。
     */
    private SalaryGapView salaryGap;
}
