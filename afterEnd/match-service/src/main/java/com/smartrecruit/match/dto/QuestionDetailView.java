package com.smartrecruit.match.dto;

import lombok.Data;

import java.util.List;

/**
 * 题目详情（T169 改造后）。
 *
 * <p>没直接返回实体 {@code InterviewQuestion}，原因有两条：
 *
 * <ol>
 *   <li><b>选项要"解析后"下发</b>。库里存的是 {@code options_json} 字符串，
 *       直接返回等于把 JSON.parse 的活丢给前端，坏数据的兜底逻辑也会跟着散到前端去。</li>
 *   <li><b>字段要能各自演化</b>。实体加一个内部字段（比如将来加个 {@code sort_no}）
 *       不该顺手改变接口契约 —— 接口形状应该是我们决定的，不是表结构决定的。</li>
 * </ol>
 *
 * <p>字段名与原来的实体保持兼容（{@code answer}/{@code analysis}/{@code tags} 等），
 * 前端不用改取值路径，只是多了 {@code options} 与 {@code correctOption}。
 */
@Data
public class QuestionDetailView {

    private Long id;

    /** 方向码。 */
    private String direction;

    /** 方向中文标签（由枚举翻译，前端不维护第二份字典）。 */
    private String directionLabel;

    /** 难度码。 */
    private String difficulty;

    /** 难度中文标签。 */
    private String difficultyLabel;

    private String question;

    /** 参考答案要点（原文照搬，不加工）。 */
    private String answer;

    /** 解析：面试官想听什么 / 常见踩坑。 */
    private String analysis;

    private String tags;

    /**
     * 解析后的选项，固定按 A→D 顺序；**没有选项时为 null**。
     *
     * <p>用 null 而不是空数组表达"这题不是选择题"：前端 `detail.options` 为真就渲染选项、
     * 为假就回退到翻卡模式，一个判断就够，不必再判长度。
     */
    private List<QuestionOption> options;

    /** 正确选项 key；与 {@link #options} 同生同灭（没有选项时也为 null）。 */
    private String correctOption;
}
