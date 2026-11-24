package com.smartrecruit.match.dto;

import lombok.Data;

import java.util.List;

/**
 * 按技能抽题的结果（T214 P1-6）。
 *
 * <p>{@code /api/question/pick} 的返回体，字段形状与 MCP Server 的
 * {@code question_pick} 工具输出对齐：
 * <pre>
 * { items: [{id, question, direction, difficulty, tags, hasOptions}], matched, total }
 * </pre>
 *
 * <p><b>为什么只给题干、不给答案</b>：与列表接口同一口径 —— 抽题是为了"先自己答一遍"，
 * 点开的那道走 {@code GET /api/question/{id}} 单独取答案、解析和选项。这里多带一个
 * {@code hasOptions} 只是让前端知道点开后是选择题还是问答题，不泄露答案。
 */
@Data
public class QuestionPickView {

    /** 命中的题目（已按 count 截断），不含答案。 */
    private List<QuestionPickItem> items;

    /** 实际返回的题数（= items.size()）。 */
    private int matched;

    /** 过滤前的题库总题数，让前端能说出"从 47 题里挑出 N 题"。 */
    private long total;

    /**
     * 抽题结果里的一道题。
     *
     * <p>{@code direction} / {@code difficulty} 直接复用中文标签（由服务层已经翻译好），
     * 前端不必再维护第二份字典。
     */
    @Data
    public static class QuestionPickItem {
        private Long id;
        private String question;
        private String direction;
        private String difficulty;
        private String tags;
        private boolean hasOptions;
    }
}
