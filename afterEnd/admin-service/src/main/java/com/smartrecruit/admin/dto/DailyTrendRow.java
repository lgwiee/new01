package com.smartrecruit.admin.dto;

import lombok.Data;

/**
 * 趋势查询的一行：某一天（或某一周起点）的投递/状态变化计数。
 *
 * <p>新增投递与状态变化是<b>两条不同的 SQL</b>（它们分别按 {@code created_at} 与
 * {@code status_changed_at} 聚合），但都映射成这一个类，便于在 Java 侧按日期对齐。
 *
 * <p>字段刻意做成包装类型：SQL 的 {@code SUM(...)} 在没有匹配行时可能返回 {@code null}，
 * 用 {@code int} 接收会静默变 0、把"没查到"和"真的是 0"混为一谈。
 */
@Data
public class DailyTrendRow {

    /** {@code yyyy-MM-dd}：按天聚合时是当天，按周聚合时由调用方归并。 */
    private String day;

    /** 该天的条数（新增投递数 / 状态变化数，取决于哪条 SQL）。 */
    private Integer cnt;

    /** 其中已进入面试及以后（INTERVIEWING / OFFER）的条数；仅状态变化查询有值。 */
    private Integer passedCnt;

    /** 其中被拒（REJECTED）的条数；仅状态变化查询有值。 */
    private Integer rejectedCnt;
}
