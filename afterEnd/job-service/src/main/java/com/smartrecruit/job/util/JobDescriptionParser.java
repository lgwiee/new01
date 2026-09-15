package com.smartrecruit.job.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 岗位描述（{@code job.description}）的容错解析器。
 *
 * <p><b>为什么单独建这个类：</b>采集端把招聘方身份、行业、规模等信息<b>平铺在描述文本里</b>
 * （形如 {@code 行业：人工智能；规模：20-99人；招聘者：吴女士；职位：人事经理；技能：…}），
 * 而 {@code job} 表并没有对应的列。这些文本是 T19「招聘方身份识别」与「岗位可信度」唯一的
 * 原始依据，所以解析必须集中在一处、可复用、可离线验证。
 *
 * <p><b>容错是第一要求，不是附加项：</b>描述是采集端的<b>原始文本</b>，格式随时可能变
 * （字段缺失、顺序变化、中英标点混用、多余空格、技能段里本身含顿号与斜杠）。
 * 本类的契约是：<b>任何输入都不抛异常</b>——解析不出来就返回空值并把原始片段放进
 * {@link ParsedDescription#getUnparsed()}，由上层降级为 UNKNOWN。
 * 理由：这个解析器跑在岗位列表、详情、可信度报告的所有链路上，
 * 它抛一次异常就是整页 500，代价远大于"这一条没解析出来"。
 *
 * <p><b>不猜：</b>只认固定键名（行业/规模/融资阶段/招聘者/职位/技能），
 * 认不出来的键原样进 {@code unparsed}，绝不按位置或模糊匹配去推断。
 */
public final class JobDescriptionParser {

    private JobDescriptionParser() {
    }

    /** 键名：行业 */
    public static final String KEY_INDUSTRY = "行业";
    /** 键名：规模 */
    public static final String KEY_SCALE = "规模";
    /** 键名：融资阶段 */
    public static final String KEY_FINANCING = "融资阶段";
    /** 键名：招聘者 */
    public static final String KEY_RECRUITER = "招聘者";
    /** 键名：职位（招聘者在公司里的职务，如 HR / 猎头顾问 / 技术总监） */
    public static final String KEY_TITLE = "职位";
    /** 键名：技能 */
    public static final String KEY_SKILLS = "技能";

    /** 分段符：中文分号与英文分号都认（采集端中英标点混用，实测两种都出现过） */
    private static final String SEGMENT_SPLIT = "[；;]";

    /**
     * 解析一段描述文本。
     *
     * @param description 原始描述，允许为 null / 空串 / 非标签串的任意文本
     * @return 解析结果，永不为 null；解析不出任何字段时 {@link ParsedDescription#isEmpty()} 为 true
     */
    public static ParsedDescription parse(String description) {
        ParsedDescription result = new ParsedDescription();
        if (description == null || description.isBlank()) {
            return result;
        }

        String[] segments = description.split(SEGMENT_SPLIT);
        for (String segment : segments) {
            if (segment == null || segment.isBlank()) {
                continue;
            }
            // 只按**第一个**冒号切：值里可能还有冒号（如"技能：A：高级、B：中级"），
            // 按最后一个切会把键吞掉一部分。
            int colon = indexOfColon(segment);
            if (colon < 0) {
                // 没有冒号 —— 可能是"岗位职责"这类纯文本段，不是标签，照实记录
                result.addUnparsed(segment.trim());
                continue;
            }
            String key = segment.substring(0, colon).trim();
            String value = segment.substring(colon + 1).trim();
            if (key.isEmpty() || value.isEmpty()) {
                // 有键无值（如"职位："写到一半被截断）—— 视为未解析出，不猜
                result.addUnparsed(segment.trim());
                continue;
            }
            if (!assign(result, key, value)) {
                result.addUnparsed(segment.trim());
            }
        }
        return result;
    }

    /** 同时认中文冒号与英文冒号，返回第一个出现的位置。 */
    private static int indexOfColon(String segment) {
        int cn = segment.indexOf('：');
        int en = segment.indexOf(':');
        if (cn < 0) {
            return en;
        }
        if (en < 0) {
            return cn;
        }
        return Math.min(cn, en);
    }

    private static boolean assign(ParsedDescription result, String key, String value) {
        switch (key) {
            case KEY_INDUSTRY:
                result.setDescriptionIndustry(value);
                return true;
            case KEY_SCALE:
                result.setDescriptionScale(value);
                return true;
            case KEY_FINANCING:
                result.setFinancingStage(value);
                return true;
            case KEY_RECRUITER:
                result.setRecruiterName(value);
                return true;
            case KEY_TITLE:
                result.setRecruiterTitle(value);
                return true;
            case KEY_SKILLS:
                result.setSkillsSegment(value);
                return true;
            default:
                return false;
        }
    }

    /**
     * 解析结果。
     *
     * <p>全部字段都可能是 null —— 这是<b>有意为之</b>：null 表示"描述里没写"，
     * 与"写了但内容为空"是两回事，上层要区分对待（前者是数据缺失，后者是数据异常）。
     */
    public static final class ParsedDescription {

        private String recruiterName;
        private String recruiterTitle;
        private String financingStage;
        private String descriptionIndustry;
        private String descriptionScale;
        private String skillsSegment;
        private final List<String> unparsed = new ArrayList<>();

        /**
         * 内部写入口。
         *
         * <p><b>为什么要它（T23 修掉的一个真 bug）：</b>原来内部代码写的是
         * {@code result.getUnparsed().add(...)}，而 {@code getUnparsed()} 返回的是
         * {@code Collections.unmodifiableList(...)} 的不可变视图 —— 一旦出现
         * <b>认不出来的键</b>（换数据源、格式变化、描述被截断），
         * 这里就会抛 {@code UnsupportedOperationException}，进而把整个岗位列表接口打成 500。
         *
         * <p>为什么 T19 期间一直没暴露：BOSS 的描述格式固定，六个键每次都被识别，
         * 压根走不到 unparsed 这条分支。接入智联（格式不同）后它立刻就会炸。
         * 也就是说这个 bug 一直在，只是被"输入恰好整齐"掩盖了。
         */
        void addUnparsed(String segment) {
            unparsed.add(segment);
        }

        /** 六个目标字段一个都没解析出来时为 true。 */
        public boolean isEmpty() {
            return recruiterName == null && recruiterTitle == null && financingStage == null
                    && descriptionIndustry == null && descriptionScale == null && skillsSegment == null;
        }

        public String getRecruiterName() {
            return recruiterName;
        }

        public void setRecruiterName(String recruiterName) {
            this.recruiterName = recruiterName;
        }

        public String getRecruiterTitle() {
            return recruiterTitle;
        }

        public void setRecruiterTitle(String recruiterTitle) {
            this.recruiterTitle = recruiterTitle;
        }

        public String getFinancingStage() {
            return financingStage;
        }

        public void setFinancingStage(String financingStage) {
            this.financingStage = financingStage;
        }

        public String getDescriptionIndustry() {
            return descriptionIndustry;
        }

        public void setDescriptionIndustry(String descriptionIndustry) {
            this.descriptionIndustry = descriptionIndustry;
        }

        public String getDescriptionScale() {
            return descriptionScale;
        }

        public void setDescriptionScale(String descriptionScale) {
            this.descriptionScale = descriptionScale;
        }

        public String getSkillsSegment() {
            return skillsSegment;
        }

        public void setSkillsSegment(String skillsSegment) {
            this.skillsSegment = skillsSegment;
        }

        /** 认不出来的原始片段。只读视图，防止调用方改坏取证原文。 */
        public List<String> getUnparsed() {
            return Collections.unmodifiableList(unparsed);
        }
    }
}
