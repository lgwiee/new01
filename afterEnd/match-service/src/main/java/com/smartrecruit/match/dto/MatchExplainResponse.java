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
}
