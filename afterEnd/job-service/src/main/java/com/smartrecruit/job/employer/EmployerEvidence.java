package com.smartrecruit.job.employer;

/**
 * 招聘方身份判定中的<b>一条</b>依据。
 *
 * <p>{@code matchedText} 是硬要求：需求书铁律 6 要求"所有标签、分数、原因必须能从库内
 * 字段推出，并能贴出原始文本引用"。没有原文引用的判定等于拍脑袋，
 * 用户无法核对，答辩也扛不住追问。
 *
 * <p>{@code source} 说明这条依据取自哪个字段（title / company_name / industry /
 * description），因为同一个词出现在标题和描述里，含义权重是不一样的 ——
 * 标题写"外包"基本就是外包岗，描述里提一句可能是公司在介绍业务范围。
 */
public class EmployerEvidence {

    /** 规则码，取自 {@link EmployerTypeConstants} 的 RULE_* 常量 */
    private String rule;

    /** 规则的中文说明，直接展示给用户/老师看 */
    private String ruleLabel;

    /** 依据来源字段：title / company_name / industry / description */
    private String source;

    /** 命中的原文片段（含前后文），必须能在原文里逐字找到 */
    private String matchedText;

    public EmployerEvidence() {
    }

    public EmployerEvidence(String rule, String ruleLabel, String source, String matchedText) {
        this.rule = rule;
        this.ruleLabel = ruleLabel;
        this.source = source;
        this.matchedText = matchedText;
    }

    public String getRule() {
        return rule;
    }

    public void setRule(String rule) {
        this.rule = rule;
    }

    public String getRuleLabel() {
        return ruleLabel;
    }

    public void setRuleLabel(String ruleLabel) {
        this.ruleLabel = ruleLabel;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getMatchedText() {
        return matchedText;
    }

    public void setMatchedText(String matchedText) {
        this.matchedText = matchedText;
    }
}
