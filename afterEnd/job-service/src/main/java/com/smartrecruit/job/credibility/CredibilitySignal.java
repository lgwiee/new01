package com.smartrecruit.job.credibility;

/**
 * 可信度评估命中的<b>一条</b>信号。
 *
 * <p>三个字段是它的全部意义所在：
 * <ul>
 *   <li>{@code code} —— 命中的是哪条规则（对应需求书 §3.2 的信号表）；</li>
 *   <li>{@code matchedText} —— 依据是什么，必须能独立复核；</li>
 *   <li>{@code evidenceType} —— 这条依据是"原文命中"还是"信息缺失"，二者含义完全不同。</li>
 * </ul>
 *
 * <p>没有这三条，可信度就退化成一个黑箱数字，用户只能选择信或不信 ——
 * 那还不如不显示。
 */
public class CredibilitySignal {

    /** 信号码，如 ANON_COMPANY */
    private String code;

    /** 信号中文名，如 匿名化公司名 */
    private String codeLabel;

    /** 风险等级：HIGH / MEDIUM / LOW / POSITIVE */
    private String riskLevel;

    /** 对分数的影响：负数为扣分，正数为加分 */
    private int delta;

    /** 证据类型：QUOTE（原文引用）/ ABSENCE（缺失事实） */
    private String evidenceType;

    /** 依据：QUOTE 时为原文片段；ABSENCE 时为"在哪儿数到几个"的取证说明。永不为 null。 */
    private String matchedText;

    /** 补充说明：为什么这条算风险 / 这条该怎么理解。给用户看的，不是给日志看的。 */
    private String note;

    public CredibilitySignal() {
    }

    public CredibilitySignal(String code, String codeLabel, String riskLevel, int delta,
                             String evidenceType, String matchedText, String note) {
        this.code = code;
        this.codeLabel = codeLabel;
        this.riskLevel = riskLevel;
        this.delta = delta;
        this.evidenceType = evidenceType;
        this.matchedText = matchedText;
        this.note = note;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getCodeLabel() {
        return codeLabel;
    }

    public void setCodeLabel(String codeLabel) {
        this.codeLabel = codeLabel;
    }

    public String getRiskLevel() {
        return riskLevel;
    }

    public void setRiskLevel(String riskLevel) {
        this.riskLevel = riskLevel;
    }

    public int getDelta() {
        return delta;
    }

    public void setDelta(int delta) {
        this.delta = delta;
    }

    public String getEvidenceType() {
        return evidenceType;
    }

    public void setEvidenceType(String evidenceType) {
        this.evidenceType = evidenceType;
    }

    public String getMatchedText() {
        return matchedText;
    }

    public void setMatchedText(String matchedText) {
        this.matchedText = matchedText;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }
}
