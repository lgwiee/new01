package com.smartrecruit.admin.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 按状态分组的统计行 —— 漏斗的原始数据。
 *
 * <p>{@code cnt} 与 {@code avgHours} 来自<b>同一条</b> {@code GROUP BY status}：
 * 漏斗各档计数和"平均停留时长"因此不可能出现两套口径互相打架的情况。
 *
 * <p><b>列别名必须与字段名对得上</b>：{@code map-underscore-to-camel-case} 只做
 * 下划线转驼峰，所以 SQL 里写的是 {@code AS avg_hours}，映射到 {@code avgHours}。
 */
@Data
public class StatusStatRow {

    /** 库里存的状态码（可能是非法值，组内非法值也会各自成组）。 */
    private String status;

    /** 该状态的行数。 */
    private Integer cnt;

    /** 该状态下的平均停留小时数；无行时为 null。 */
    private BigDecimal avgHours;
}
