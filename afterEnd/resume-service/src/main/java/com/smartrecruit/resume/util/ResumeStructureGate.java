package com.smartrecruit.resume.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 简历「结构门」（T167）：在调用模型之前，纯本地判"这份正文到底像不像一份简历"。
 *
 * <p><b>为什么需要它</b>：T105/T106 的两道门都太宽 ——
 * <ul>
 *   <li>闸门一只有"正文不到 20 个字"才拦，<b>有字就放行</b>；</li>
 *   <li>闸门二 {@code hasAnyResumeContent} 是<b>或</b>逻辑，姓名/联系方式/教育/工作/技能
 *       命中任意一个就放行。</li>
 * </ul>
 * 于是一份合同、一张报价单、一篇论文，只要里面出现<b>一个手机号</b>或<b>一个公司名</b>，
 * 两道门全过，模型就会把"甲方联系人"当成求职者姓名落库。用户实测现象就是这么来的。
 *
 * <p><b>本门要求四条同时成立</b>（缺一条就拒，并把缺哪条说出来）：
 * <ol>
 *   <li>身份线索：手机号 或 邮箱 或「姓名：」这类标签；</li>
 *   <li>经历线索：「教育/学历/毕业/院校」<b>或</b>「工作/项目/实习」任一类；</li>
 *   <li>简历段落词至少命中 {@code minSectionHits} 类（教育、工作/项目、技能、
 *       求职意向、自我评价、证书/奖项 —— 共 6 类）；</li>
 *   <li>正文去空白后不少于 {@code minChars} 字。</li>
 * </ol>
 *
 * <p><b>刻意不做的事</b>：不看"有没有公司名"、不要求"必须有工作经历"。
 * 应届生没有工作经历是常态，毕业设计的用户本身就是应届生 ——
 * 所以经历线索允许"教育 / 项目 / 实习"任一类，宁可放宽这一条，
 * 也不要为了拦合同而把应届生简历一起拦掉。
 *
 * <p><b>为什么写成纯函数</b>：它零依赖、零 IO、零网络，可以被单测直接覆盖到每个分支；
 * 而"一次解析 = 一次真实付费调用"这件事，只有在调用之前判准了才算省下钱。
 */
public final class ResumeStructureGate {

    /** 缺项码：正文太短。 */
    public static final String MISSING_TOO_SHORT = "TOO_SHORT";
    /** 缺项码：没有身份线索。 */
    public static final String MISSING_NO_IDENTITY = "NO_IDENTITY";
    /** 缺项码：没有经历线索。 */
    public static final String MISSING_NO_EXPERIENCE = "NO_EXPERIENCE";
    /** 缺项码：命中的简历段落类别数不够。 */
    public static final String MISSING_FEW_SECTIONS = "INSUFFICIENT_SECTIONS";

    /**
     * 手机号：1[3-9] 开头共 11 位，允许数字之间夹一个空格/横线
     * （OCR 常把 13800138000 吐成 "138 0013 8000"、"138-0013-8000"）。
     *
     * <p><b>为什么把分隔符写进正则，而不是"先去掉所有空格再匹配"</b>：
     * 后者会跨行粘连 —— "…8000\n2019.09-2023.06 某某大学…" 被粘成
     * 一长串数字 138001380002019，手机号反而匹配不上了。
     * 这个坑在单测 {@code phoneWithSeparatorsRecognized} 里实际踩到过。
     *
     * <p>前后各一个 {@code (?<!\d)}/{@code (?!\d)}：避免命中长数字串的中段
     * （订单号、身份证号里的 11 位片段）。
     */
    private static final Pattern PHONE =
            Pattern.compile("(?<!\\d)1[3-9]\\d(?:[ \\t\\u00A0\\-]?\\d){8}(?!\\d)");

    /** 邮箱：宽松版，够用即可 —— 这一条只是"身份线索"，不是校验器。 */
    private static final Pattern EMAIL =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    /**
     * 「姓名：」类标签。
     *
     * <p>只认带冒号的形态：PDF 抽出来的正文里"姓名"两个字单独出现的场景太少，
     * 而"甲方姓名：xxx"这种确实该算身份线索 —— 它算不算简历交给段落类别数去判。
     */
    private static final Pattern NAME_LABEL = Pattern.compile(
            "(姓\\s*名|名\\s*字)\\s*[:：]|(^|\\n)\\s*name\\s*[:：]", Pattern.CASE_INSENSITIVE);

    /**
     * 六类简历段落词。命中一类算一类，同一类里命中多个词只算 1 类。
     *
     * <p>词表刻意用"简历里才会成段出现"的词，不用「公司」「大学」这类到处都有的词 ——
     * 论文的作者单位一定带"大学"，报价单一定带"公司"，把它们算进段落词，
     * 结构门就等于给非简历开后门。
     */
    private static final Map<String, String> SECTIONS = new LinkedHashMap<>();

    static {
        // 1) 教育：注意**不含**裸「大学 / 学院」—— 论文的作者单位写法就是"XX大学"
        SECTIONS.put("教育",
                "教育经历|教育背景|教育|学历|毕业|院校|学位|本科|专科|大专|硕士|博士|研究生"
                        + "|就读|主修|专业课程|GPA");
        // 2) 工作 / 项目 / 实习：这是"经历"的三大来源，合并成一类
        SECTIONS.put("工作/项目",
                "工作经历|工作经验|工作内容|工作职责|项目经验|项目经历|项目描述|实习经历|实习"
                        + "|任职|就职|在职|担任|岗位职责|主要职责");
        // 3) 技能：应届生简历里最稳的一类（"熟悉 Java / 掌握 MySQL"）
        SECTIONS.put("技能",
                "技能|技术栈|专业技能|熟悉|掌握|精通|熟练使用|开发工具");
        // 4) 求职意向 / 期望
        SECTIONS.put("求职意向",
                "求职意向|求职|期望职位|期望岗位|期望薪资|期望城市|期望工作地|意向岗位"
                        + "|应聘岗位|意向城市|期望");
        // 5) 自我评价
        SECTIONS.put("自我评价",
                "自我评价|个人评价|自我介绍|个人简介|个人优势|自我描述|个人总结|自我鉴定");
        // 6) 证书 / 奖项
        SECTIONS.put("证书/奖项",
                "证书|奖项|荣誉|奖学金|获奖|认证|资格证|英语四级|英语六级|CET");
    }

    /** 预编译后的段落词，避免每份简历都重新编译 6 次。 */
    private static final Map<String, Pattern> SECTION_PATTERNS = new LinkedHashMap<>();

    static {
        SECTIONS.forEach((name, regex) ->
                SECTION_PATTERNS.put(name, Pattern.compile(regex, Pattern.CASE_INSENSITIVE)));
    }

    private ResumeStructureGate() {
    }

    /**
     * 结构门的判定结果。
     *
     * @param resume          四条是否同时成立
     * @param compactChars    去空白后的字数
     * @param identityHit     是否命中身份线索
     * @param experienceHit   是否命中经历线索
     * @param sectionNames    命中的段落类别名（保持声明顺序）
     * @param missing         没满足的条件码，按 {@code TOO_SHORT → NO_IDENTITY →
     *                        NO_EXPERIENCE → INSUFFICIENT_SECTIONS} 排序；全满足时为空
     * @param requiredChars   本次生效的字数下限（便于日志/文案说清"差多少"）
     * @param requiredSections 本次生效的段落类别数下限
     */
    public record Result(boolean resume,
                         int compactChars,
                         boolean identityHit,
                         boolean experienceHit,
                         List<String> sectionNames,
                         List<String> missing,
                         int requiredChars,
                         int requiredSections) {

        /** 命中的段落类别数。 */
        public int sectionHits() {
            return sectionNames == null ? 0 : sectionNames.size();
        }

        /** 给日志用的结构化一行：{@code missing=[NO_IDENTITY,INSUFFICIENT_SECTIONS]}。 */
        public String missingText() {
            return "[" + String.join(",", missing) + "]";
        }

        /**
         * 给用户看的一句话原因。
         *
         * <p>要求是"说清为什么"，所以逐条列出**没满足的那几条**，而不是笼统说"没有识别到"。
         * 长度控制在 200 字以内（{@code error_message} 是 varchar(500)，还要留前缀）。
         */
        public String reasonText() {
            List<String> parts = new ArrayList<>();
            if (missing.contains(MISSING_TOO_SHORT)) {
                parts.add("正文太短（去空白后 " + compactChars + " 字，至少要 " + requiredChars + " 字）");
            }
            if (missing.contains(MISSING_NO_IDENTITY)) {
                parts.add("没有身份线索（手机号 / 邮箱 / 姓名标签一个都没有）");
            }
            if (missing.contains(MISSING_NO_EXPERIENCE)) {
                parts.add("没有经历线索（教育 / 工作 / 项目 / 实习都没提到）");
            }
            if (missing.contains(MISSING_FEW_SECTIONS)) {
                String hit = sectionHits() == 0
                        ? "一类都没命中"
                        : "只命中 " + sectionHits() + " 类（" + String.join("、", sectionNames) + "）";
                parts.add("简历段落" + hit + "，至少要 " + requiredSections + " 类"
                        + "（教育 / 工作项目 / 技能 / 求职意向 / 自我评价 / 证书奖项）");
            }
            return "这份文件看起来不是简历：" + String.join("；", parts)
                    + "。请上传 PDF/Word 格式的简历，或手动填写。";
        }
    }

    /**
     * 判一份正文是否"像简历"。
     *
     * @param text            文件正文（可为 null）
     * @param minChars        去空白后的字数下限
     * @param minSectionHits  段落类别数下限
     */
    public static Result evaluate(String text, int minChars, int minSectionHits) {
        int charsFloor = Math.max(0, minChars);
        int sectionsFloor = Math.max(0, minSectionHits);

        String body = text == null ? "" : text;
        int compactChars = body.replaceAll("\\s+", "").length();

        boolean identityHit = hasIdentity(body);
        List<String> sectionNames = matchSections(body);
        boolean experienceHit = hasExperience(sectionNames);

        List<String> missing = new ArrayList<>();
        if (compactChars < charsFloor) {
            missing.add(MISSING_TOO_SHORT);
        }
        if (!identityHit) {
            missing.add(MISSING_NO_IDENTITY);
        }
        if (!experienceHit) {
            missing.add(MISSING_NO_EXPERIENCE);
        }
        if (sectionNames.size() < sectionsFloor) {
            missing.add(MISSING_FEW_SECTIONS);
        }

        return new Result(missing.isEmpty(), compactChars, identityHit, experienceHit,
                List.copyOf(sectionNames), List.copyOf(missing), charsFloor, sectionsFloor);
    }

    /** 身份线索：手机 / 邮箱 / 姓名标签，命中任一即可。 */
    private static boolean hasIdentity(String text) {
        if (text.isBlank()) {
            return false;
        }
        if (NAME_LABEL.matcher(text).find()) {
            return true;
        }
        if (EMAIL.matcher(text).find()) {
            return true;
        }
        return PHONE.matcher(text).find();
    }

    /**
     * 经历线索：教育类或工作/项目/实习类命中任一。
     *
     * <p>不看段落类别数、也不要求"必须有工作经历" —— 应届生只有教育经历也是合格简历。
     * 这里直接复用段落词命中结果，避免对同一段正文再扫一遍。
     *
     * <p><b>刻意不做的兜底</b>：不拿裸「项目」当经历线索 —— 报价单的第一行常常就是
     * "项目名称：XX 设备采购"，论文的致谢里也有"基金项目"。加了这条，等于给非简历开后门，
     * 而真简历里的"项目经验 / 项目经历 / 实习"段落词本来就已覆盖。
     */
    private static boolean hasExperience(List<String> sectionNames) {
        return sectionNames.contains("教育") || sectionNames.contains("工作/项目");
    }

    private static List<String> matchSections(String text) {
        List<String> hits = new ArrayList<>();
        if (text.isBlank()) {
            return hits;
        }
        SECTION_PATTERNS.forEach((name, pattern) -> {
            if (pattern.matcher(text).find()) {
                hits.add(name);
            }
        });
        return hits;
    }
}
