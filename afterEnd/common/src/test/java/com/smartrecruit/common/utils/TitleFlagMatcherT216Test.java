package com.smartrecruit.common.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * T216 对拍：TitleFlagMatcher 从 job-service 迁到 common 后，行为必须逐例不变。
 *
 * <p>参考实现 {@link Legacy} 是 T201 原类的逐字拷贝（只换了类名、并复用同一个规则模型），
 * 不依赖新实现。20 条标题 × 5 条规则逐项比 {@code matches}，再比 {@code reasonIfFlagged}；
 * 同时给每条标题写死期望标记，防止"两份实现一起错"的自证。
 *
 * <p>纯内存测试：不连 DB、不起 Spring、不发采集请求。
 */
class TitleFlagMatcherT216Test {

    /** 5 条覆盖 contains / regex / 坏正则 / 大写规则 / 停用规则的固定规则集。 */
    private static final List<TitleFilterRule> RULES = List.of(
            rule("销售", "contains", 1),
            rule("SALES", "contains", 1),
            rule("收银|导购", "regex", 1),
            rule("[未闭合", "regex", 1),      // 坏正则：必须当不命中，不能抛
            rule("客服", "contains", 0));     // 停用：不能生效

    /** 20 条标题 + 写死的期望标记（null = 不命中）。 */
    private static final Object[][] CASES = {
            {"电话销售专员", "title_blacklist"},
            {"销售总监", "title_blacklist"},
            {"JAVA Sales 经理", "title_blacklist"},
            {"java sales 经理", "title_blacklist"},
            {"门店收银员", "title_blacklist"},
            {"导购/营业员", "title_blacklist"},
            {"Java开发工程师", null},
            {"客服代表", null},              // 唯一匹配的规则是停用规则
            {"收银员", "title_blacklist"},
            {"[未闭合", null},               // 坏正则只是规则，标题本身不命中别的规则
            {"销售", "title_blacklist"},
            {"  销售  ", "title_blacklist"},
            {"", null},
            {"   ", null},
            {null, null},
            {"SALES MANAGER", "title_blacklist"},
            {"sales assistant", "title_blacklist"},
            {"高级JAVA工程师", null},
            {"行政/人事专员", null},
            {"收银督导", "title_blacklist"}
    };

    @Test
    @DisplayName("T216-1 20 条标题：新实现与 T201 参考实现逐例一致，且符合写死期望")
    void parity20TitlesAgainstLegacy() {
        assertEquals(20, CASES.length, "对拍样本必须恰好 20 条");
        for (Object[] c : CASES) {
            String title = (String) c[0];
            String expected = (String) c[1];

            // 1) 每条规则逐项对拍
            for (TitleFilterRule rule : RULES) {
                assertEquals(
                        Legacy.matches(title, rule.getPattern(), rule.getMatchType()),
                        TitleFlagMatcher.matches(title, rule.getPattern(), rule.getMatchType()),
                        "matches 漂移：title=" + title + ", pattern=" + rule.getPattern());
            }

            // 2) 整体判定：新旧一致 + 写死期望
            String legacy = Legacy.reasonIfFlagged(title, RULES);
            String actual = TitleFlagMatcher.reasonIfFlagged(title, RULES);
            assertEquals(legacy, actual, "reasonIfFlagged 漂移：title=" + title);
            assertEquals(expected, actual, "写死期望不符：title=" + title);
        }
    }

    @Test
    @DisplayName("T216-2 空规则表 / 全 null 元素 / 坏正则不抛异常、不误标")
    void defensiveCasesStillMatchLegacy() {
        assertFalse(TitleFlagMatcher.matches(null, "销售", "contains"));
        assertFalse(TitleFlagMatcher.matches("   ", "销售", "contains"));
        assertFalse(TitleFlagMatcher.matches("销售总监", "", "contains"));
        assertFalse(TitleFlagMatcher.matches("销售总监", null, "contains"));
        assertFalse(TitleFlagMatcher.matches("收银员", "[未闭合", "regex"));

        List<TitleFilterRule> withNull = java.util.Arrays.asList(
                null, rule("销售", "contains", null));
        assertEquals(Legacy.reasonIfFlagged("电话销售专员", withNull),
                TitleFlagMatcher.reasonIfFlagged("电话销售专员", withNull));
        assertEquals(null, TitleFlagMatcher.reasonIfFlagged("电话销售专员", List.of()));
        assertEquals(null, TitleFlagMatcher.reasonIfFlagged("电话销售专员", null));
        assertEquals("title_blacklist", TitleFlagMatcher.REASON_TITLE_BLACKLIST);
    }

    private static TitleFilterRule rule(String pattern, String matchType, Integer enabled) {
        TitleFilterRule r = new TitleFilterRule();
        r.setId(1L);
        r.setPattern(pattern);
        r.setMatchType(matchType);
        r.setAction("flag");
        r.setEnabled(enabled);
        return r;
    }

    /** T201 原实现逐字拷贝，作为对拍参考；不调用 {@link TitleFlagMatcher}。 */
    private static final class Legacy {
        private static final int REGEX_FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

        static boolean matches(String title, String pattern, String matchType) {
            if (title == null || title.isBlank() || pattern == null || pattern.isBlank()) {
                return false;
            }
            if ("regex".equalsIgnoreCase(matchType)) {
                try {
                    return Pattern.compile(pattern, REGEX_FLAGS).matcher(title).find();
                } catch (PatternSyntaxException e) {
                    return false;
                }
            }
            return title.toLowerCase(Locale.ROOT).contains(pattern.toLowerCase(Locale.ROOT));
        }

        static String reasonIfFlagged(String title, List<TitleFilterRule> rules) {
            if (rules == null || rules.isEmpty()) {
                return null;
            }
            for (TitleFilterRule rule : rules) {
                if (rule == null || rule.getEnabled() == null || rule.getEnabled() != 1) {
                    continue;
                }
                if (matches(title, rule.getPattern(), rule.getMatchType())) {
                    return "title_blacklist";
                }
            }
            return null;
        }
    }
}
