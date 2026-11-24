package com.smartrecruit.job.util;

import com.smartrecruit.job.entity.Job;
import com.smartrecruit.common.utils.TitleFilterRule;
import com.smartrecruit.common.utils.TitleFlagMatcher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T201 单元测试：相关性判定、标题规则匹配、keywordScope 三值、排序稳定。
 *
 * <p>全部纯内存计算，不连 DB、不起 Spring、不发采集请求。
 *
 * <p><b>为什么把 keywordScope 的 WHERE 语义也在这里测一遍</b>：
 * SQL 侧的实现在 {@code JobMapper.xml#jobMatchConditions} 的 {@code <choose>} 里，
 * MyBatis 动态 SQL 不方便纯单测覆盖；这里用 {@link RelevanceMatcher#hitUnderScope}
 * 这份同语义的 Java 实现覆盖三值，再由真接口验收（scope=title 时 total 等于
 * 标题命中行数）交叉验证 SQL 没有漂移。报告里会如实写明这是"双实现 + 对账"。
 */
class T201RelevanceTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 10, 20, 10, 0);

    // ==================== 1. matchScope / relevance 三情形 ====================

    @Test
    @DisplayName("A1 标题命中 → title / high / rank0")
    void titleHit() {
        RelevanceMatcher.Match m = RelevanceMatcher.judge(
                "Java开发工程师", "某科技公司", "Java培训经历优先", "Java");
        assertEquals("title", m.matchScope());
        assertEquals("high", m.relevance());
        assertEquals(0, m.rank());
    }

    @Test
    @DisplayName("A2 只有公司名命中 → title_company / medium / rank1")
    void companyHit() {
        RelevanceMatcher.Match m = RelevanceMatcher.judge(
                "运营专员", "Java培训中心", "日常运营", "Java");
        assertEquals("title_company", m.matchScope());
        assertEquals("medium", m.relevance());
        assertEquals(1, m.rank());
    }

    @Test
    @DisplayName("A3 仅内容命中 → description / low / rank2")
    void descriptionHitOnly() {
        RelevanceMatcher.Match m = RelevanceMatcher.judge(
                "运营专员", "某科技公司", "岗位要求了解 Java 培训体系", "Java");
        assertEquals("description", m.matchScope());
        assertEquals("low", m.relevance());
        assertEquals(2, m.rank());
    }

    @Test
    @DisplayName("A4 三个字段都命中 → 标题优先，只算 high")
    void titleWinsWhenAllMatch() {
        RelevanceMatcher.Match m = RelevanceMatcher.judge(
                "Java工程师", "Java科技", "Java 相关经验", "Java");
        assertEquals("title", m.matchScope());
        assertEquals("high", m.relevance());
        assertEquals(0, m.rank());
    }

    @Test
    @DisplayName("A5 大小写不敏感：小写关键词命中大写标题；大写关键词命中小写标题")
    void caseInsensitive() {
        assertEquals("high", RelevanceMatcher.judge("JAVA开发工程师", "x", null, "java").relevance());
        assertEquals("high", RelevanceMatcher.judge("java开发工程师", "x", null, "JAVA").relevance());
        assertEquals("medium", RelevanceMatcher.judge("运营", "Java培训中心", null, "jAvA").relevance());
    }

    @Test
    @DisplayName("A6 空标题/空公司名不参与命中，不能被当成标题命中")
    void blankFieldsNeverHit() {
        assertEquals(2, RelevanceMatcher.judge(null, null, "Java", "Java").rank());
        assertEquals(2, RelevanceMatcher.judge("   ", "", "Java", "Java").rank());
        assertEquals(1, RelevanceMatcher.judge("", "Java科技", null, "Java").rank());
    }

    @Test
    @DisplayName("A7 没搜关键词 → 不判定（null/null/rank0），排序退回改前口径")
    void noKeyword() {
        RelevanceMatcher.Match m = RelevanceMatcher.judge("Java工程师", "x", "y", null);
        assertNull(m.matchScope());
        assertNull(m.relevance());
        assertEquals(0, m.rank());
        assertEquals(0, RelevanceMatcher.judge("Java工程师", "x", "y", "   ").rank());
    }

    @Test
    @DisplayName("A8 三字段都不命中 → 仍给 description/low 兜底，保证每条结果都带判定")
    void fallbackIsLow() {
        RelevanceMatcher.Match m = RelevanceMatcher.judge("运营", "某公司", "无", "Java");
        assertEquals("description", m.matchScope());
        assertEquals("low", m.relevance());
    }

    // ==================== 2. 标题规则匹配（contains / regex / 大小写 / 空标题） ====================

    @Test
    @DisplayName("B1 contains 命中 / 不命中")
    void ruleContains() {
        assertTrue(TitleFlagMatcher.matches("电话销售专员", "销售", "contains"));
        assertFalse(TitleFlagMatcher.matches("Java开发工程师", "销售", "contains"));
    }

    @Test
    @DisplayName("B2 contains 大小写不敏感（英文规则）")
    void ruleContainsCaseInsensitive() {
        assertTrue(TitleFlagMatcher.matches("JAVA Sales 经理", "sales", "contains"));
        assertTrue(TitleFlagMatcher.matches("java sales 经理", "SALES", "contains"));
    }

    @Test
    @DisplayName("B3 regex 命中 + 坏正则不抛异常、按不命中处理")
    void ruleRegex() {
        assertTrue(TitleFlagMatcher.matches("门店收银员", "收银|导购", "regex"));
        assertFalse(TitleFlagMatcher.matches("Java开发", "收银|导购", "regex"));
        assertFalse(TitleFlagMatcher.matches("收银员", "[未闭合", "regex"));
    }

    @Test
    @DisplayName("B4 空标题 / 空规则一律不标记")
    void ruleBlankNeverMatches() {
        assertFalse(TitleFlagMatcher.matches(null, "销售", "contains"));
        assertFalse(TitleFlagMatcher.matches("   ", "销售", "contains"));
        assertFalse(TitleFlagMatcher.matches("销售总监", "", "contains"));
        assertFalse(TitleFlagMatcher.matches("销售总监", null, "contains"));
    }

    @Test
    @DisplayName("B5 reasonIfFlagged：启用规则命中返回固定标记；停用规则不生效")
    void flagReason() {
        TitleFilterRule on = rule("销售", "contains", 1);
        TitleFilterRule off = rule("客服", "contains", 0);
        assertEquals("title_blacklist",
                TitleFlagMatcher.reasonIfFlagged("电话销售专员", List.of(on, off)));
        assertNull(TitleFlagMatcher.reasonIfFlagged("客服代表", List.of(off)));
        assertNull(TitleFlagMatcher.reasonIfFlagged("Java开发工程师", List.of(on, off)));
        assertNull(TitleFlagMatcher.reasonIfFlagged("销售", List.of()));
    }

    // ==================== 3. keywordScope 三值 ====================

    @Test
    @DisplayName("C1 取值归一：不传/空串=all，大小写不敏感，非法值=null")
    void keywordScopeParsing() {
        assertEquals(RelevanceMatcher.KeywordScope.ALL, RelevanceMatcher.KeywordScope.from(null));
        assertEquals(RelevanceMatcher.KeywordScope.ALL, RelevanceMatcher.KeywordScope.from("  "));
        assertEquals(RelevanceMatcher.KeywordScope.ALL, RelevanceMatcher.KeywordScope.from("ALL"));
        assertEquals(RelevanceMatcher.KeywordScope.TITLE, RelevanceMatcher.KeywordScope.from(" title "));
        assertEquals(RelevanceMatcher.KeywordScope.TITLE_COMPANY,
                RelevanceMatcher.KeywordScope.from("title_company"));
        assertNull(RelevanceMatcher.KeywordScope.from("whatever"));
        assertFalse(RelevanceMatcher.KeywordScope.isValid("whatever"));
        assertTrue(RelevanceMatcher.KeywordScope.isValid(null));
    }

    @Test
    @DisplayName("C2 scope=title 只认标题；公司名/JD 命中都算不命中")
    void scopeTitle() {
        assertFalse(RelevanceMatcher.hitUnderScope(
                RelevanceMatcher.KeywordScope.TITLE, "运营专员", "Java科技", "Java培训", "Java"));
        assertTrue(RelevanceMatcher.hitUnderScope(
                RelevanceMatcher.KeywordScope.TITLE, "Java工程师", "x", "y", "Java"));
    }

    @Test
    @DisplayName("C3 scope=title_company 认标题+公司名，不认 JD")
    void scopeTitleCompany() {
        assertTrue(RelevanceMatcher.hitUnderScope(
                RelevanceMatcher.KeywordScope.TITLE_COMPANY, "运营", "Java科技", "y", "Java"));
        assertFalse(RelevanceMatcher.hitUnderScope(
                RelevanceMatcher.KeywordScope.TITLE_COMPANY, "运营", "x", "Java培训", "Java"));
    }

    @Test
    @DisplayName("C4 scope=all（默认）三字段任一命中 —— 与改造前 WHERE 同语义")
    void scopeAll() {
        assertTrue(RelevanceMatcher.hitUnderScope(
                RelevanceMatcher.KeywordScope.ALL, "x", "x", "Java培训", "Java"));
        assertTrue(RelevanceMatcher.hitUnderScope(
                RelevanceMatcher.KeywordScope.ALL, "x", "Java科技", "x", "Java"));
        assertTrue(RelevanceMatcher.hitUnderScope(
                RelevanceMatcher.KeywordScope.ALL, "Java工程师", "x", "x", "Java"));
        assertFalse(RelevanceMatcher.hitUnderScope(
                RelevanceMatcher.KeywordScope.ALL, "运营", "x", "x", "Java"));
        // 没传 scope = 归一成 all（不是"不加条件"），命中/不命中都与 all 逐项一致
        assertEquals(
                RelevanceMatcher.hitUnderScope(RelevanceMatcher.KeywordScope.ALL, "运营", "x", "x", "Java"),
                RelevanceMatcher.hitUnderScope(null, "运营", "x", "x", "Java"));
        assertEquals(
                RelevanceMatcher.hitUnderScope(RelevanceMatcher.KeywordScope.ALL, "Java工程师", "x", "x", "Java"),
                RelevanceMatcher.hitUnderScope(null, "Java工程师", "x", "x", "Java"));
        // 没搜关键词时不加任何 WHERE 条件，任何 scope 都放行
        assertTrue(RelevanceMatcher.hitUnderScope(
                RelevanceMatcher.KeywordScope.TITLE, "运营", "x", "x", null));
    }

    // ==================== 4. 排序稳定 ====================

    @Test
    @DisplayName("D1 相关性优先：high 组整体在 medium/low 前；同档按发布时间倒序")
    void relevanceFirstThenPublishedDesc() {
        Job highNew = job(1L, "Java开发工程师", "A公司", "长沙", T0.plusDays(1));
        Job highOld = job(2L, "JAVA后端", "B公司", "深圳", T0);
        Job medium = job(3L, "运营专员", "Java培训中心", "广州", T0.plusDays(20));
        Job low = job(4L, "行政助理", "C公司", "北京", T0.plusDays(30));
        // low 那行的 published_at 最晚，若没按相关性优先它会排第一。

        Comparator<JobListAggregator.Group> order = t201Order("Java");
        List<JobListAggregator.Group> groups = JobListAggregator.group(
                List.of(low, medium, highOld, highNew), order);

        assertEquals(List.of(1L, 2L, 3L, 4L),
                groups.stream().map(g -> g.representative().getId()).toList(),
                "应为 rank0 两条(按时间倒序) → rank1 → rank2");
    }

    @Test
    @DisplayName("D2 排序稳定：同一输入重复排序结果逐字相同；无关键词时退回改前顺序")
    void sortIsStableAndNoKeywordKeepsOldOrder() {
        List<Job> rows = List.of(
                job(1L, "Java开发", "A公司", "长沙", T0.plusDays(1)),
                job(2L, "运营", "Java科技", "广州", T0.plusDays(5)),
                job(3L, "行政", "B公司", "深圳", T0.plusDays(3)));

        List<Long> first = JobListAggregator.group(rows, t201Order("Java"))
                .stream().map(g -> g.representative().getId()).toList();
        List<Long> second = JobListAggregator.group(rows, t201Order("Java"))
                .stream().map(g -> g.representative().getId()).toList();
        assertEquals(first, second, "同样的输入两次排序必须一致");

        // 没关键词 = 原来的 BY_PUBLISHED：时间倒序 2 → 3 → 1
        List<Long> oldOrder = JobListAggregator.group(rows)
                .stream().map(g -> g.representative().getId()).toList();
        assertEquals(List.of(2L, 3L, 1L), oldOrder, "无关键词时保持改造前的发布时间倒序");
        assertEquals(JobListAggregator.group(rows, JobListAggregator.byPublishedOrder())
                .stream().map(g -> g.representative().getId()).toList(), oldOrder,
                "重载传原 comparator 与旧 group(rows) 行为一致");
    }

    // ==================== helpers ====================

    /** 与 JobServiceImpl#t201GroupOrder 同口径的组排序。 */
    private static Comparator<JobListAggregator.Group> t201Order(String keyword) {
        return Comparator
                .comparingInt((JobListAggregator.Group g) -> RelevanceMatcher.rankOf(
                        g.representative().getTitle(),
                        g.representative().getCompanyName(),
                        g.representative().getDescription(), keyword))
                .thenComparing(JobListAggregator.byPublishedOrder());
    }

    private static TitleFilterRule rule(String pattern, String matchType, int enabled) {
        TitleFilterRule r = new TitleFilterRule();
        r.setPattern(pattern);
        r.setMatchType(matchType);
        r.setAction("flag");
        r.setEnabled(enabled);
        return r;
    }

    private static Job job(Long id, String title, String company, String city, LocalDateTime published) {
        Job j = new Job();
        j.setId(id);
        j.setSource("boss");
        j.setTitle(title);
        j.setCompanyName(company);
        j.setCity(city);
        j.setPublishedAt(published);
        j.setLastSeenAt(published);
        return j;
    }
}
