package com.smartrecruit.match.dto;

import lombok.Data;

import java.util.List;

/**
 * 题库列表的分页结果（T67 §B）。
 *
 * <p>不复用 MyBatis-Plus 的 {@code Page} 直接对外：那样会把 {@code orders}、{@code optimizeCountSql}
 * 这类内部字段一起序列化给前端，接口形状会随框架版本变化。这里只暴露前端真正要用的 5 个字段 ——
 * 接口契约由我们自己定，不由框架定。
 */
@Data
public class QuestionPageView {

    /** 当前页的题目（不含答案，见 {@link QuestionView}）。 */
    private List<QuestionView> records;

    /** 满足筛选条件的总条数（不是当前页条数）。 */
    private long total;

    /** 当前页码，从 1 开始。 */
    private long page;

    /** 每页条数。 */
    private long size;

    /** 总页数，= ceil(total / size)。前端据此决定"下一页"能不能点。 */
    private long pages;
}
