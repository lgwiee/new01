package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * 题库列表里的一行（T67 §B）。
 *
 * <p><b>刻意不含 {@code answer} / {@code analysis}</b>：列表页只负责"挑一道题"，
 * 答案要用户点了才展开 —— 这既符合"先自己答一遍再看答案"的练习习惯，
 * 也让列表接口的响应体积稳定（题目再多也不会把整库答案一次拉到前端）。
 * 点开的那一道走 {@code GET /api/question/{id}} 单独取。
 */
@Data
public class QuestionView {

    private Long id;

    /** 方向码（QuestionDirection 的 code）。 */
    private String direction;

    /** 方向中文标签 —— 由后端翻译，前端不维护第二份字典。 */
    private String directionLabel;

    /** 难度码（QuestionDifficulty 的 code）。 */
    private String difficulty;

    /** 难度中文标签。 */
    private String difficultyLabel;

    /** 题干。 */
    private String question;

    /** 标签，逗号分隔。 */
    private String tags;

    /**
     * T169：这道题能不能做选择题（{@code options_json} 合法 4 项 <b>且</b> {@code correct_option} 合法）。
     *
     * <p><b>这里刻意只给一个布尔值，不给选项正文</b>：列表一页 10 条，
     * 每条 4 段、每段最多 120 字，一次就是 4800 字 —— 而用户在列表里根本看不到选项。
     * 想看选项就去点开详情，那才是真正要用它的地方。
     *
     * <p>同时它也是前端"全部 / 只做选择题"筛选的依据。
     */
    private boolean hasOptions;
}
