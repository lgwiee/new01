package com.smartrecruit.match.service.rule;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 规则内核的产出（T46）。
 *
 * <p>与 {@link com.smartrecruit.match.dto.MatchExplainResponse} 的区别：
 * 这里<b>每一条建议都带着它的来源</b>（{@link AdviceItem#sourceKind} + {@link AdviceItem#sourceRef}）。
 * 对外接口只把 {@code text} 发给前端（页面上不需要显示"依据"），
 * 但来源留在本对象里，供离线自检脚本逐条打印"建议 ↔ 来源"的对应关系。
 *
 * <p>为什么非得把来源留下来：E1 的铁律是"不许编造"。
 * 一条没有来源的建议，事后无法证明它不是编的 —— 留下来才能被机械校验。
 */
@Data
public class RuleAdvice {

    /** 匹配理由（只复述已算出的事实）。 */
    private String matchReason;

    /** 匹配理由的来源说明，仅用于自检打印。 */
    private String matchReasonSource;

    private List<AdviceItem> interviewTips = new ArrayList<>();

    private List<AdviceItem> resumeAdvice = new ArrayList<>();

    /**
     * 一条建议 + 它的出处。
     *
     * @param text       给前端展示的文案
     * @param sourceKind 来源种类：{@code gaps} / {@code gapNotes} / {@code highlights}
     *                   / {@code requirements} / {@code score} / {@code profile} / {@code job}
     * @param sourceRef  来源原文，例如那条 gapNote 的完整字符串、那条 requirement 的 name
     */
    public record AdviceItem(String text, String sourceKind, String sourceRef) {}
}
