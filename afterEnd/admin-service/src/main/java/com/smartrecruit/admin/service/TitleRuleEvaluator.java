package com.smartrecruit.admin.service;

import com.smartrecruit.common.utils.TitleFilterRule;
import com.smartrecruit.common.utils.TitleFlagMatcher;

import java.util.ArrayList;
import java.util.List;

/**
 * T216：采集入库前的纯判定（不查库、不写库）。
 *
 * <p>匹配逻辑直接复用 common 的 {@link TitleFlagMatcher}，admin 侧不再写第二套 contains/regex。
 * 这里只决定"这条要不要跳过入库"以及"命中了哪几条规则"：
 * <ul>
 *   <li>{@code enforce=false}（默认）：任何规则命中都照常入库，只把命中记进日志；</li>
 *   <li>{@code enforce=true}：只有命中 drop 规则才跳过入库；flag 命中仍照常入库。</li>
 * </ul>
 * 当前库里 drop=0 条，所以默认开关下线上行为与改造前逐字一致。
 */
public final class TitleRuleEvaluator {

    private TitleRuleEvaluator() {
    }

    public record Decision(boolean skipIngest, List<TitleFilterRule> hits) {
    }

    /**
     * @param title      采集结果标题（null/空白一律不命中，交给 common 判定）
     * @param flagRules  启用的 flag 规则
     * @param dropRules  启用的 drop 规则
     * @param enforce    title.filter.enforce
     */
    public static Decision evaluate(String title, List<TitleFilterRule> flagRules,
                                    List<TitleFilterRule> dropRules, boolean enforce) {
        List<TitleFilterRule> hits = new ArrayList<>();
        boolean dropHit = false;
        if (flagRules != null) {
            for (TitleFilterRule rule : flagRules) {
                if (rule != null && TitleFlagMatcher.matches(
                        title, rule.getPattern(), rule.getMatchType())) {
                    hits.add(rule);
                }
            }
        }
        if (dropRules != null) {
            for (TitleFilterRule rule : dropRules) {
                if (rule != null && TitleFlagMatcher.matches(
                        title, rule.getPattern(), rule.getMatchType())) {
                    hits.add(rule);
                    dropHit = true;
                }
            }
        }
        return new Decision(enforce && dropHit, hits);
    }
}
