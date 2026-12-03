package com.smartrecruit.match.service;

import com.smartrecruit.match.dto.QuestionDetailView;
import com.smartrecruit.match.dto.QuestionPageView;

/**
 * 面试题库的只读访问（T67 §B）。
 *
 * <p>刻意只有两个方法，都是读：题库是随仓库走的静态种子，业务侧没有写入口 ——
 * 想改题目就去改 {@code afterEnd/sql/e2_interview_question.sql} 并重跑，
 * 这样"题库内容的每一次变化"都留在版本历史里，可 review、可追溯。
 */
public interface QuestionService {

    /**
     * 分页列表，可按方向 / 难度筛选。
     *
     * <p>筛选值是**英文码或中文标签都认**（由枚举类统一解析）；认不出来的值直接拒绝，
     * 不静默当成"不筛选" —— 否则前端传错参数时会拿到一个"看起来正常但其实是全量"的结果，
     * 比报错更难排查。
     *
     * @param direction  方向码/标签，可为 null（不筛选）
     * @param difficulty 难度码/标签，可为 null（不筛选）
     * @param page       页码，从 1 开始；小于 1 时按 1 处理
     * @param size       每页条数；非正数或过大时收敛到合法区间
     */
    QuestionPageView list(String direction, String difficulty, int page, int size);

    /**
     * 单题详情（含参考答案、解析，以及 T169 新增的 A/B/C/D 选项）。
     *
     * <p>题目不存在时抛出 IllegalArgumentException（→ 业务码 400）。
     * <b>选项数据坏掉时不会抛异常</b>：{@code options} 会是 null，题目照常返回，
     * 前端据此回退到问答形态。
     */
    QuestionDetailView get(Long id);
}
