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
}
