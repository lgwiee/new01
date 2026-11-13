package com.smartrecruit.job.util;

import java.util.Locale;

/**
 * T201：搜索关键词的「命中字段判定」与相关性排序权重（纯函数，可单测）。
 *
 * <h3>口径（工单新口径：不删结果，只判定 + 标记 + 排序）</h3>
 * <table border="1">
 *   <tr><th>命中字段</th><th>matchScope</th><th>relevance</th><th>rank</th></tr>
 *   <tr><td>title</td><td>title</td><td>high</td><td>0</td></tr>
 *   <tr><td>company_name（标题未命中）</td><td>title_company</td><td>medium</td><td>1</td></tr>
 *   <tr><td>description（前两者都未命中）</td><td>description</td><td>low</td><td>2</td></tr>
 * </table>
 * 标题命中优先：一行同时命中多个字段时只算最高那档。
 *
 * <p><b>命名撞车的说明</b>：{@code matchScope} 的 {@code title_company} 表示
 * 「公司名字段命中」这一档，而请求参数 {@code keywordScope} 的 {@code title_company}
 * 表示「WHERE 条件查标题+公司名」—— 两者含义不同，前者是<b>结果</b>上的判定，
 * 后者是<b>查询</b>上的范围。工单同时用了这两个词，这里按字面实现，不擅自改名。
 *
 * <p><b>description 不是真 JD</b>：STATE.md 已证 {@code job.description} 存的是
 * T19 标签串 / 元数据（真 JD 正文在 {@code jd_text}）。但改造前的
 * {@code jobMatchConditions} 查的就是 description，验收要求「默认 all 结果集与改前
 * 完全一致」，所以本单不去动查询列 —— low 这一档的准确说法是
 * 「仅非标题、非公司名的文本字段命中」，报告里会如实点明。
 *
 * <p>大小写：统一 {@code toLowerCase(Locale.ROOT)} 后 contains，与 MySQL
 * {@code utf8mb4_0900_ai_ci} 的 LIKE（不区分大小写）以及
 * {@link JobListAggregator} 的归一化口径一致。
 */
public final class RelevanceMatcher {

    public static final String MS_TITLE = "title";
    public static final String MS_TITLE_COMPANY = "title_company";
    public static final String MS_DESCRIPTION = "description";

    public static final String REL_HIGH = "high";
    public static final String REL_MEDIUM = "medium";
    public static final String REL_LOW = "low";

    private RelevanceMatcher() {
    }

    /** 请求参数 keywordScope：影响 WHERE 查哪些列。默认 all（与改造前逐字一致）。 */
    public enum KeywordScope {
        TITLE("title"),
        TITLE_COMPANY("title_company"),
        ALL("all");

        private final String value;

        KeywordScope(String value) {
            this.value = value;
        }

        public String value() {
            return value;
        }

        /** null / 空串 = 没传 = 默认 all；非法值返回 null 交给 Controller 判 400。 */
        public static KeywordScope from(String raw) {
            if (raw == null || raw.isBlank()) {
                return ALL;
            }
            for (KeywordScope s : values()) {
                if (s.value.equalsIgnoreCase(raw.trim())) {
                    return s;
                }
            }
            return null;
        }

        public static boolean isValid(String raw) {
            return from(raw) != null;
        }
    }

    /** 判定结果：matchScope / relevance 直接写进列表 VO，rank 只用于排序。 */
    public record Match(String matchScope, String relevance, int rank) {
    }

    /**
     * 判定一条结果的命中字段。
     *
     * <p>keyword 为空时返回 {@code (null, null, 0)}：不做相关性判定，
     * 所有行同 rank，排序退回原来的 {@code published_at DESC, id DESC}。
     * 这样「不搜关键词」的列表与改造前<b>逐字一致</b>。
     *
     * <p>三个字段都没命中时（正常查询下不会出现，因为 WHERE 至少命中一个）
     * 仍给 {@code description / low} 兜底，保证「每条结果都带判定」不出现 null。
     */
    public static Match judge(String title, String companyName, String description, String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return new Match(null, null, 0);
        }
        String kw = keyword.toLowerCase(Locale.ROOT);
        if (contains(title, kw)) {
            return new Match(MS_TITLE, REL_HIGH, 0);
        }
        if (contains(companyName, kw)) {
            return new Match(MS_TITLE_COMPANY, REL_MEDIUM, 1);
        }
        if (contains(description, kw)) {
            return new Match(MS_DESCRIPTION, REL_LOW, 2);
        }
        return new Match(MS_DESCRIPTION, REL_LOW, 2);
    }

    /** 排序权重：0/1/2，越小越靠前。 */
    public static int rankOf(String title, String companyName, String description, String keyword) {
        return judge(title, companyName, description, keyword).rank();
    }

    /**
     * 与 {@code JobMapper.xml#jobMatchConditions} 的 keyword 分支<b>同语义</b>的
     * Java 实现，供单测覆盖 keywordScope 三种取值；SQL 侧另有真接口验收交叉验证。
     *
     * <p>这里刻意不去"生成 SQL 字符串"—— 两份实现靠验收对账防止漂移，
     * 报告里会写明这是双实现及其验证方式。
     */
    public static boolean hitUnderScope(KeywordScope scope, String title, String companyName,
                                        String description, String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return true;
        }
        KeywordScope s = scope == null ? KeywordScope.ALL : scope;
        String kw = keyword.toLowerCase(Locale.ROOT);
        if (s == KeywordScope.TITLE) {
            return contains(title, kw);
        }
        if (s == KeywordScope.TITLE_COMPANY) {
            return contains(title, kw) || contains(companyName, kw);
        }
        return contains(title, kw) || contains(companyName, kw) || contains(description, kw);
    }

    private static boolean contains(String field, String lowerKeyword) {
        return field != null && !field.isBlank()
                && field.toLowerCase(Locale.ROOT).contains(lowerKeyword);
    }
}
