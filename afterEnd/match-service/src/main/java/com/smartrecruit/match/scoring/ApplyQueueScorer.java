package com.smartrecruit.match.scoring;

import com.smartrecruit.match.dto.ApplyQueueScoreDetail;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T221 审阅队列的打分器（设计文档 §2 的四项满分口径）。
 *
 * <pre>
 *   40 分：技能覆盖率 = 命中数 / 岗位要求的技能数
 *   20 分：薪资在期望区间内（任一侧信息缺失 → 10 分中性）
 *   20 分：城市/区匹配（期望为空 → 10 分中性）
 *   20 分：标题相关性 = 命中的关键词数 / 关键词总数（关键词为空 → 10 分中性）
 * </pre>
 *
 * <p><b>纯静态、零依赖</b>：和 {@link MatchScoringEngine} 同一个理由 ——
 * 分数是页面上"为什么排这个位置"的唯一依据，必须能脱离数据库、脱离 Spring 容器
 * 被单测钉死。数据装配交给 service，这里只算。
 *
 * <p><b>四分项怎么存</b>：表结构由设计文档固定，没有为分项单列字段。
 * 所以 reason 以固定前缀 {@code 技能=x/40;薪资=x/20;城市=x/20;标题=x/20|} 开头，
 * 后面才是人话；页面展开「看理由」时由 {@link #parseScoreDetail(String)} 解析回来。
 * 这样刷新页面、重新登录，四个分项都还在。
 */
public final class ApplyQueueScorer {

    /** reason 固定前缀的头两个 token：有它才算"走过打分器"。 */
    private static final String SCORED_PREFIX = "技能=";

    /**
     * T230 未评分行的 reason。**故意不以 {@link #SCORED_PREFIX} 开头**，
     * 这样 {@link #isScored} 不需要额外标记列就能把它认出来。
     */
    public static final String UNSCORED_REASON = "未评分：该岗位没有技能标签，未参与评分";

    private static final Pattern RANGE = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*[-~－—]\\s*(\\d+(?:\\.\\d+)?)");
    private static final Pattern SINGLE = Pattern.compile("(\\d+(?:\\.\\d+)?)");
    private static final Pattern DETAIL_PREFIX = Pattern.compile(
            "技能=(\\d+)/40;薪资=(\\d+)/20;城市=(\\d+)/20;标题=(\\d+)/20\\|");

    private ApplyQueueScorer() {
    }

    /** 一次打分的全部产物。 */
    public static final class Breakdown {
        public final int total;
        public final int skill;
        public final int salary;
        public final int city;
        public final int title;
        public final List<String> hitSkills;
        public final List<String> missSkills;
        public final String reason;

        Breakdown(int total, int skill, int salary, int city, int title,
                  List<String> hitSkills, List<String> missSkills, String reason) {
            this.total = total;
            this.skill = skill;
            this.salary = salary;
            this.city = city;
            this.title = title;
            this.hitSkills = hitSkills;
            this.missSkills = missSkills;
            this.reason = reason;
        }
    }

    /**
     * @param keyword        本轮检索关键词（标题相关性用）
     * @param expectedCity   简历期望城市，可空
     * @param expectedSalary 简历期望薪资原文（如 15-30K），可空
     * @param resumeSkills   简历技能名列表，可空
     * @param title          岗位标题
     * @param city           岗位城市
     * @param district       岗位城区，可空
     * @param salary         岗位薪资原文，可空
     * @param jobSkills      岗位要求的技能名列表，可空
     */
    public static Breakdown score(String keyword, String expectedCity, String expectedSalary,
                                  List<String> resumeSkills, String title, String city,
                                  String district, String salary, List<String> jobSkills) {
        List<String> required = dedupe(jobSkills);
        Set<String> owned = normalizedSet(resumeSkills);

        List<String> hit = new ArrayList<>();
        List<String> miss = new ArrayList<>();
        for (String skill : required) {
            if (owned.contains(normalize(skill))) {
                hit.add(skill);
            } else {
                miss.add(skill);
            }
        }
        // 岗位没写技能时不能因为 0/0 给满分 —— 给中性 20，和"没有期望薪资"同口径。
        int skillScore = required.isEmpty() ? 20 : (int) Math.round(hit.size() * 40.0 / required.size());

        int salaryScore = scoreSalary(expectedSalary, salary);
        int cityScore = scoreCity(expectedCity, city, district);
        int titleScore = scoreTitle(keyword, title);

        int total = clamp(skillScore + salaryScore + cityScore + titleScore, 0, 100);
        return new Breakdown(total, skillScore, salaryScore, cityScore, titleScore,
                hit, miss, buildReason(skillScore, salaryScore, cityScore, titleScore,
                        hit, miss, salaryScore, cityScore, titleScore));
    }

    /** 从 reason 的固定前缀还原四分项；缺前缀的老数据返回全 0，不抛异常。 */
    public static ApplyQueueScoreDetail parseScoreDetail(String reason) {
        ApplyQueueScoreDetail detail = new ApplyQueueScoreDetail();
        if (reason == null) {
            return detail;
        }
        Matcher m = DETAIL_PREFIX.matcher(reason);
        if (m.find()) {
            detail.setSkill(Integer.parseInt(m.group(1)));
            detail.setSalary(Integer.parseInt(m.group(2)));
            detail.setCity(Integer.parseInt(m.group(3)));
            detail.setTitle(Integer.parseInt(m.group(4)));
        }
        return detail;
    }

    /**
     * T230：这一行到底有没有被评分器算过。
     *
     * <p>判据（工单原话）：{@code reason} 不以 {@code 技能=} 开头，<b>或</b>
     * {@code hitSkills} 与 {@code missSkills} 都为空 → <b>未评分</b>。
     *
     * <p>为什么要第二条：岗位没写技能时，打分器会给技能项 20 分中性分并照常写出前缀
     * （{@code 技能=20/40;…}），但 hit/miss 两个列表都是空的 —— 分数里没有一点
     * "技能匹配"的事实，画成进度条就是在把中性分冒充成评估结果（id=8 就是这种）。
     *
     * <p>这是前后端共用的**单一真源**：列表排序（SQL 里同口径的表达式）、
     * {@code ApplyQueueView.scored}、INBOUND 落库"没技能就不评分"都认它。
     * 前端在拿不到 {@code scored} 字段时（老后端未重启）用同样的规则兜底。
     *
     * @return true = 已评分；false = 未评分（页面显示「未评分」、不画四条进度条、排在已评分之后）
     */
    public static boolean isScored(String reason, List<String> hitSkills, List<String> missSkills) {
        if (!hasText(reason) || !reason.startsWith(SCORED_PREFIX)) {
            return false;
        }
        boolean noHits = hitSkills == null || hitSkills.isEmpty();
        boolean noMiss = missSkills == null || missSkills.isEmpty();
        return !(noHits && noMiss);
    }

    // ==================== 四个分项 ====================

    private static int scoreSalary(String expected, String jobSalary) {
        if (!hasText(expected) || !hasText(jobSalary)) {
            return 10; // 没有期望（或岗位没写薪资）→ 文档要求的中性分
        }
        int[] exp = parseKRange(expected);
        int[] job = parseKRange(jobSalary);
        if (exp == null || job == null) {
            return 10;
        }
        if (job[1] >= exp[0]) {
            return 20; // 岗位上限够得到期望下限，或在期望之上
        }
        int gap = exp[0] - job[1]; // 差多少 K
        return clamp(20 - gap * 2, 0, 20);
    }

    /**
     * 城市匹配（T221 修复）。
     *
     * <p><b>为什么不能只比 {@code equals}/{@code contains} 原串</b>：简历里的期望城市常是
     * 「广州市」或带区，采集端返回的岗位城市常是「广州·越秀区·东风中路」这种拼接串；
     * 旧实现只去掉**末尾一个**行政区后缀，于是「广州市越秀」对「广州越秀区东风中路」
     * 双向都判不中，白白落 0。
     *
     * <p>现在的判据按从强到弱三步：归一后相等 → 双向包含（「广州」⊂「广州越秀…」）
     * → 前 2 个汉字兜底（处理中间还夹着「市/区」的情况）。只要命中就记 20。
     */
    private static int scoreCity(String expectedCity, String city, String district) {
        if (!hasText(expectedCity)) {
            return 10;
        }
        if (!hasText(city) && !hasText(district)) {
            return 0;
        }
        String exp = placeStem(expectedCity);
        String job = placeStem((city == null ? "" : city) + (district == null ? "" : district));
        if (exp.isEmpty() || job.isEmpty()) {
            return 0;
        }
        if (exp.equals(job)) {
            return 20;
        }
        if (job.contains(exp) || exp.contains(job)) {
            return 20;
        }
        String expHead = headHanzi(exp, 2);
        String jobHead = headHanzi(job, 2);
        if (expHead.length() >= 2 && expHead.equals(jobHead)) {
            return 20;
        }
        return 0;
    }

    private static int scoreTitle(String keyword, String title) {
        if (!hasText(keyword)) {
            return 10;
        }
        if (!hasText(title)) {
            return 0;
        }
        String lowerTitle = title.toLowerCase(Locale.ROOT);
        String[] tokens = keyword.toLowerCase(Locale.ROOT).split("[\\s,，/、+]+");
        int hits = 0;
        int counted = 0;
        for (String raw : tokens) {
            String token = raw.trim();
            if (token.isEmpty()) {
                continue;
            }
            counted++;
            if (lowerTitle.contains(token)) {
                hits++;
            }
        }
        return counted == 0 ? 10 : (int) Math.round(hits * 20.0 / counted);
    }

    // ==================== 人话理由 ====================

    private static String buildReason(int skill, int salary, int city, int title,
                                      List<String> hit, List<String> miss,
                                      int salaryScore, int cityScore, int titleScore) {
        StringBuilder sb = new StringBuilder(220);
        sb.append(SCORED_PREFIX).append(skill).append("/40;薪资=").append(salary)
                .append("/20;城市=").append(city).append("/20;标题=").append(title).append("/20|");

        if (!hit.isEmpty()) {
            sb.append("命中 ").append(joinTop(hit, 6));
        } else {
            sb.append("技能未命中");
        }
        if (!miss.isEmpty()) {
            sb.append("；缺失 ").append(joinTop(miss, 4));
        }
        // 文案必须由分值决定，不能出现"城市=0/20 却写一致"这种自相矛盾。
        if (salaryScore == 20) {
            sb.append("；薪资在期望区间内");
        } else if (salaryScore == 10) {
            sb.append("；薪资缺少可比信息，给中性分");
        } else if (salaryScore > 0) {
            sb.append("；薪资低于期望");
        } else {
            sb.append("；薪资明显低于期望");
        }
        if (cityScore == 20) {
            sb.append("；地点与期望一致");
        } else if (cityScore == 10) {
            sb.append("；未提供期望地点，给中性分");
        } else {
            // 用「不符」而不是「不一致」：后者字面包含「一致」，会让"0 分不得出现一致"的断言自相矛盾。
            sb.append("；城市与期望不符");
        }
        if (titleScore == 20) {
            sb.append("；标题命中关键词");
        }
        return sb.toString();
    }

    /** 只保留用户看得懂的简短理由，防止 reason 超过 500 列。 */
    private static String joinTop(List<String> values, int limit) {
        List<String> picked = new ArrayList<>();
        for (String v : values) {
            if (picked.size() >= limit) {
                break;
            }
            if (hasText(v)) {
                picked.add(v.trim());
            }
        }
        return String.join("、", picked);
    }

    // ==================== 小工具 ====================

    /** 解析 "15-30K" → [15,30]；"15K" → [15,15]；解析不了返回 null。 */
    static int[] parseKRange(String text) {
        if (!hasText(text)) {
            return null;
        }
        // 日薪/时薪不能当 K 月薪比：150-200元/天 若当成 150-200K，薪资分会假满分。
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("元/天") || lower.contains("元/日") || lower.contains("/天")
                || lower.contains("日薪") || lower.contains("元/时")) {
            return null;
        }
        Matcher range = RANGE.matcher(text);
        if (range.find()) {
            int lo = (int) Math.round(Double.parseDouble(range.group(1)));
            int hi = (int) Math.round(Double.parseDouble(range.group(2)));
            if (hi < lo) {
                int t = lo;
                lo = hi;
                hi = t;
            }
            return new int[]{lo, hi};
        }
        // 只有单值时才认 K 口径；"150-200元/天" 之类不做换算，按中性分处理。
        if (!text.toLowerCase(Locale.ROOT).contains("k")) {
            return null;
        }
        Matcher single = SINGLE.matcher(text);
        if (single.find()) {
            int v = (int) Math.round(Double.parseDouble(single.group(1)));
            return new int[]{v, v};
        }
        return null;
    }

    /** 技能名归一：忽略大小写、空格、连字符与点（SpringBoot / spring-boot / Spring Boot 视为同一项）。 */
    static String normalize(String skill) {
        if (skill == null) {
            return "";
        }
        return skill.toLowerCase(Locale.ROOT).replaceAll("[\\s._\\-+/]", "");
    }

    private static Set<String> normalizedSet(List<String> skills) {
        Set<String> set = new LinkedHashSet<>();
        if (skills != null) {
            for (String s : skills) {
                if (hasText(s)) {
                    set.add(normalize(s));
                }
            }
        }
        return set;
    }

    private static List<String> dedupe(List<String> skills) {
        if (skills == null || skills.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> seen = new LinkedHashSet<>();
        List<String> out = new ArrayList<>();
        for (String s : skills) {
            if (hasText(s) && seen.add(s.trim())) {
                out.add(s.trim());
            }
        }
        return out;
    }

    /**
     * 地点归一：去掉分隔符（· / 空格 / - / 括号等），再把**末尾**的行政区后缀循环剥掉。
     *
     * <pre>
     *   "广州市"                → "广州"
     *   "广州·越秀区·东风中路"   → "广州越秀区东风中路"（"路"不是后缀，保留）
     *   "广州市越秀区"          → "广州市越秀"（中间那个"市"不在末尾，留给前 2 字兜底）
     * </pre>
     */
    static String placeStem(String value) {
        if (value == null) {
            return "";
        }
        String s = value.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[\\s·\\-—_,，/、()（）\\[\\]【】]+", "");
        String prev;
        do {
            prev = s;
            s = s.replaceAll("(特别行政区|自治州|新区|省|市|区|县)$", "");
        } while (!s.equals(prev));
        return s;
    }

    /** 取前 n 个汉字（按 code point）；不足 n 个就返回全部汉字。用于城市前缀兜底。 */
    static String headHanzi(String value, int n) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (int i = 0; i < value.length() && count < n; ) {
            int cp = value.codePointAt(i);
            if (cp >= 0x4E00 && cp <= 0x9FFF) {
                sb.appendCodePoint(cp);
                count++;
            }
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
