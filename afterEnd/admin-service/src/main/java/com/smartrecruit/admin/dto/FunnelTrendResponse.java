package com.smartrecruit.admin.dto;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 投递漏斗的时间趋势（{@code GET /api/admin/application-funnel/trend}，T60 / E4）。
 *
 * <h3>口径（答辩会被问，务必照这里答）</h3>
 * <ul>
 *   <li><b>时区</b>：JVM 默认时区（本项目为 GMT+8）。日期切分在 <b>Java 侧</b>用
 *       {@link LocalDate} 算好再传给 SQL，SQL 只做 {@code >= from AND < to} 的比较，
 *       不依赖数据库会话时区。</li>
 *   <li><b>新增投递</b>：按 {@code created_at} 归属到某一天。</li>
 *   <li><b>状态变化 / 进面试 / 被拒</b>：按 {@code status_changed_at} 归属。
 *       库里只存"当前状态 + 上次变更时刻"，<b>没有状态流水表</b>，所以
 *       "某天进面试 N 条"= 当前处于面试及以后、且最后一次变更发生在这一天的条数；
 *       <b>不等于</b>"历史上曾经进过面试的条数"。</li>
 *   <li><b>进面试</b>：{@code INTERVIEWING} 或 {@code OFFER}，与漏斗
 *       {@code passDefinition} 同源（{@code ApplicationStatus.isInterviewReached()}）。
 *       "被看了一眼"（VIEWED）不算。</li>
 * </ul>
 */
@Data
public class FunnelTrendResponse {

    /** 生成时刻（服务端本地时区）。 */
    private LocalDateTime generatedAt;

    /** 时区说明：写进响应，免得"本周从哪天开始"靠猜。 */
    private String timezone;

    /** 粒度：{@code day} / {@code week}。 */
    private String granularity;

    /** 时间窗起点（含）。按周聚合时对齐到周一。 */
    private LocalDate from;

    /** 时间窗终点（<b>不含</b>）。 */
    private LocalDate toExclusive;

    /** 该窗口内的新增投递合计，用于一眼核对"序列之和 == 合计"。 */
    private int totalNew;

    /** 该窗口内的状态变化合计。 */
    private int totalStatusChanged;

    /** 该窗口内进入面试及以后的合计。 */
    private int totalInterviewReached;

    /** 该窗口内被拒的合计。 */
    private int totalRejected;

    /** 时间轴，按 {@link #from} 升序、中间不跳空（没有数据的日子补 0）。 */
    private List<TrendPoint> points = new ArrayList<>();

    /** 口径说明，直接展示给看板的读者。 */
    private String definition;

    /**
     * 参数被纠正时的说明（例如 {@code days=500} 被压到上限 90）。
     * 正常入参时为空串，前端可直接判空决定是否显示。
     */
    private String paramNote;

    /** 时间轴上的一个点。 */
    @Data
    public static class TrendPoint {

        /** 按天粒度 = 当天日期；按周粒度 = 该周周一。 */
        private LocalDate bucketStart;

        /** 展示用标签：{@code 2026-09-17} 或 {@code 2026-09-14 ~ 2026-09-20}。 */
        private String label;

        /** 新增投递数（按 created_at）。 */
        private int newApplications;

        /** 状态变化数（按 status_changed_at）。 */
        private int statusChanged;

        /** 其中进入面试及以后的条数。 */
        private int interviewReached;

        /** 其中被拒的条数。 */
        private int rejected;
    }
}
