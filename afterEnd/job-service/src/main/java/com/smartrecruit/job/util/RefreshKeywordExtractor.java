package com.smartrecruit.job.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T23 / P1：从岗位标题里抽"重新采集时该搜什么"。
 *
 * <p><b>为什么需要它：</b>刷新的动作是"拿一个关键词去平台重新搜"，
 * 而关键词只能从已有数据里来 —— 我们手上只有 title。
 *
 * <p><b>为什么必须允许失败：</b>需求书明确要求"抽不出来就返回 null 并如实标注，
 * 不要瞎编查询词"。这不是保守 —— 用错误的关键词去采集，
 * 采回来的会是<b>另一批岗位</b>，比不采更糟：它会让覆盖率看起来上去了，
 * 实际刷新的根本不是那一条。所以本类宁可返回 null，也要让调用方知道
 * "这条需要人工指定关键词"。
 *
 * <p><b>实现上的克制：</b>没有引入任何分词库（铁律 3：不加依赖），
 * 只做两级匹配：先查已知岗位名清单，再退化到"最长的连续片段"。
 * 两级都失败就返回 null。
 */
public final class RefreshKeywordExtractor {

    private RefreshKeywordExtractor() {
    }

    /** 抽取来源，随结果一起返回，让人能判断这个关键词有多可靠。 */
    public static final String SOURCE_KNOWN = "TITLE_KNOWN_ROLE";
    public static final String SOURCE_TOKEN = "TITLE_LONGEST_TOKEN";
    public static final String SOURCE_NONE = "NONE";

    /** 抽不出来时的说明文案。 */
    public static final String NONE_NOTE = "标题里抽不出可用的查询词，需人工指定后再刷新";

    /** 最短可用关键词长度。低于这个长度的词（如"开发"）搜出来的结果太发散。 */
    private static final int MIN_KEYWORD_LENGTH = 2;

    /**
     * 已知岗位名清单，按"越长越优先"排列，匹配时取第一个命中。
     *
     * <p>只放本项目库里真实出现过的岗位名 —— 不放"Java""Python"这种过于宽泛的词
     * （搜出来会是整个语言的所有岗位，不是这一条），也不放没验证过的猜测。
     */
    private static final List<String> KNOWN_ROLES = List.of(
            "嵌入式软件工程师", "大模型算法", "算法工程师", "网络安全员", "slam算法",
            "前端开发工程师", "后端开发工程师", "测试工程师", "运维工程师",
            "产品经理", "项目经理", "UI设计师", "ui设计师", "UI设计",
            "数据开发", "大数据开发", "Java开发", "python开发", "Python开发",
            "React", "Vue", "嵌入式", "网络安全", "算法", "前端", "后端"
    );

    /** 需要剔除的噪声片段（括号里的、常见的招聘修饰语）。 */
    private static final Pattern BRACKET = Pattern.compile("[\\[\\]【】（）()《》<>|/\\\\-]");

    private static final List<String> NOISE = List.of(
            "急招", "招聘", "高薪", "五险一金", "包吃住", "包吃", "包住",
            "可接受无经验", "接受无经验", "无经验", "应届生", "应届", "经验不限",
            "实习", "全职", "兼职", "远程", "在家办公", "双休", "年终奖",
            "线上面试", "直招", "正式", "合同制", "外包项目", "外包岗位", "外包",
            "初中高级", "初高级", "高级", "中级", "初级"
    );

    /** 抽取结果。 */
    public static class Keyword {

        private final String value;
        private final String source;
        private final String note;

        Keyword(String value, String source, String note) {
            this.value = value;
            this.source = source;
            this.note = note;
        }

        /** 关键词；抽不出来时为 null */
        public String getValue() {
            return value;
        }

        public String getSource() {
            return source;
        }

        public String getNote() {
            return note;
        }
    }

    /**
     * 从标题里抽查询词。
     *
     * <p>任何输入都不会抛异常 —— 这是硬要求：刷新候选列表要遍历全库，
     * 一条脏标题抛异常会让整个接口 500。
     *
     * @param title 岗位标题，可为 null
     * @return 抽取结果，{@code getValue()} 可能为 null
     */
    public static Keyword extract(String title) {
        if (title == null || title.isBlank()) {
            return new Keyword(null, SOURCE_NONE, "标题为空，无法抽取查询词");
        }

        // 第一级：已知岗位名清单。命中它最可靠，因为这些词在本项目库里真实存在。
        for (String role : KNOWN_ROLES) {
            if (title.toLowerCase(Locale.ROOT).contains(role.toLowerCase(Locale.ROOT))) {
                return new Keyword(role, SOURCE_KNOWN, null);
            }
        }

        // 第二级：清洗后取最长的连续片段。
        String cleaned = title;
        for (String noise : NOISE) {
            cleaned = cleaned.replace(noise, " ");
        }
        Matcher bracketMatcher = BRACKET.matcher(cleaned);
        cleaned = bracketMatcher.replaceAll(" ");

        List<String> tokens = new ArrayList<>();
        for (String token : cleaned.split("[\\s,，、·+]+")) {
            String trimmed = token.trim();
            // 只保留中英文与数字，去掉 ·#* 等符号残留
            trimmed = trimmed.replaceAll("[^\\u4e00-\\u9fa5A-Za-z0-9]", "");
            if (trimmed.length() >= MIN_KEYWORD_LENGTH) {
                tokens.add(trimmed);
            }
        }
        if (tokens.isEmpty()) {
            return new Keyword(null, SOURCE_NONE, NONE_NOTE);
        }
        tokens.sort((a, b) -> Integer.compare(b.length(), a.length()));
        String longest = tokens.get(0);
        return new Keyword(longest, SOURCE_TOKEN, "由标题最长片段退化得到，精确度低于已知岗位名，建议人工复核");
    }
}
