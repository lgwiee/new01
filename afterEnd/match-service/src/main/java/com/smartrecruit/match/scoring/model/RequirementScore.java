package com.smartrecruit.match.scoring.model;

import lombok.Data;

/**
 * 岗位要求的某一条的判定结果（需求书 4.4 的 {@code requirements[]}）。
 *
 * <p>每条都必须同时给出 <b>importance（重要性）</b> 与 <b>evidence（证据来源）</b>，
 * 这两个字段是"可解释"的全部意义所在 —— 没有它们，用户看到的只是一个不能追问的分数。
 */
@Data
public class RequirementScore {

    /** 要求名，如 {@code Java}、{@code 学历要求：本科}、{@code 前端开发能力（推断）}。 */
    private String name;

    /** critical / high / meaningful / preferred / low_signal，见 {@code MatchScoreConstants}。 */
    private String importance;

    /** stated / structural / inferred，见 {@code MatchScoreConstants}。 */
    private String evidence;

    /**
     * JD 原文引用，<b>只在 evidence=stated 时非空</b>，且必须是 description 里的原样子串，不许转述。
     * 验收 6 会用脚本断言"该引用真的出现在 description 里"。
     */
    private String jdQuote;

    /** strong / partial / missing。 */
    private String match;

    /**
     * 是否构成"硬性缺口"。计算必须遵守铁律 B 的单向闸门：
     * {@code evidence=inferred} 时<b>恒为 false</b>。
     */
    private boolean blocking;

    /** 这条判定的补充说明（如相近命中的 weight、结构化来源的字段名）。 */
    private String note;
}
