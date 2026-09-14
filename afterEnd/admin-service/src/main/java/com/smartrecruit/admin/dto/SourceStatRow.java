package com.smartrecruit.admin.dto;

import lombok.Data;

/**
 * 按来源渠道分组的统计行（"各来源通过率"的分子分母）。
 *
 * <p>三个分母/分子分支都由调用方把状态码列表传进来算
 * （见 {@code ApplicationStatMapper.statsBySource}），SQL 里**不写状态字面量** ——
 * 状态定义只在 {@code ApplicationStatus} 一处，写进 SQL 就是第二处，迟早会不一致。
 *
 * <p>列别名与字段名严格对应：{@code passed_cnt} → {@code passedCnt}
 * （{@code map-underscore-to-camel-case} 只做下划线转驼峰）。
 */
@Data
public class SourceStatRow {

    /** 来源渠道码。 */
    private String source;

    /** 该来源的投递总数。 */
    private Integer cnt;

    /** 已进面试 / 已 offer 的条数。 */
    private Integer passedCnt;

    /** 已拒绝的条数。 */
    private Integer rejectedCnt;

    /** 还在初步阶段（待投递/已投递/已查看）的条数。 */
    private Integer progressCnt;
}
