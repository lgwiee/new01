package com.smartrecruit.admin.service;

import com.smartrecruit.common.utils.TitleFilterRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** T216：入库前判定的纯单测；不发采集、不起 Spring、不连 DB。 */
class TitleRuleEvaluatorT216Test {

    private static final TitleFilterRule SALES = rule(1L, "销售", "contains", "flag");
    private static final TitleFilterRule CLEANER = rule(2L, "保洁", "contains", "drop");

    @Test
    @DisplayName("默认 enforce=false：flag / drop 命中都照常入库，且都记命中")
    void defaultEnforceNeverDrops() {
        TitleRuleEvaluator.Decision flag = TitleRuleEvaluator.evaluate(
                "电话销售专员", List.of(SALES), List.of(CLEANER), false);
        assertFalse(flag.skipIngest());
        assertEquals(List.of(SALES), flag.hits());

        TitleRuleEvaluator.Decision drop = TitleRuleEvaluator.evaluate(
                "办公楼保洁员", List.of(SALES), List.of(CLEANER), false);
        assertFalse(drop.skipIngest());
        assertEquals(List.of(CLEANER), drop.hits(),
                "drop 规则在默认开关下也要打标，否则测不出『只标记不删除』");
    }

    @Test
    @DisplayName("enforce=true：只有 drop 命中才拦截；flag 命中仍入库")
    void enforceOnlyDropsDropRules() {
        assertTrue(TitleRuleEvaluator.evaluate(
                "办公楼保洁员", List.of(SALES), List.of(CLEANER), true).skipIngest());
        assertFalse(TitleRuleEvaluator.evaluate(
                "电话销售专员", List.of(SALES), List.of(CLEANER), true).skipIngest());
    }

    @Test
    @DisplayName("未命中 / 空规则 / 空标题：不命中、不拦截")
    void noHitKeepsLegacyBehavior() {
        TitleRuleEvaluator.Decision none = TitleRuleEvaluator.evaluate(
                "Java开发工程师", List.of(SALES), List.of(CLEANER), true);
        assertFalse(none.skipIngest());
        assertTrue(none.hits().isEmpty());
        assertTrue(TitleRuleEvaluator.evaluate(null, List.of(SALES), List.of(CLEANER), true)
                .hits().isEmpty());
        assertTrue(TitleRuleEvaluator.evaluate("销售", List.of(), List.of(), true)
                .hits().isEmpty());
    }

    @Test
    @DisplayName("用 common 的匹配口径：regex / 大小写 / 坏正则与查询侧一致")
    void usesCommonMatcher() {
        TitleFilterRule regex = rule(3L, "收银|导购", "regex", "flag");
        TitleFilterRule bad = rule(4L, "[未闭合", "regex", "flag");
        TitleFilterRule upper = rule(5L, "SALES", "contains", "flag");

        assertEquals(1, TitleRuleEvaluator.evaluate("门店收银员", List.of(regex, bad), List.of(), false)
                .hits().size());
        assertTrue(TitleRuleEvaluator.evaluate("JAVA Sales 经理", List.of(upper), List.of(), false)
                .hits().size() == 1);
        assertTrue(TitleRuleEvaluator.evaluate("收银员", List.of(bad), List.of(), false)
                .hits().isEmpty());
    }

    private static TitleFilterRule rule(long id, String pattern, String matchType, String action) {
        TitleFilterRule r = new TitleFilterRule();
        r.setId(id);
        r.setPattern(pattern);
        r.setMatchType(matchType);
        r.setAction(action);
        r.setEnabled(1);
        return r;
    }
}
