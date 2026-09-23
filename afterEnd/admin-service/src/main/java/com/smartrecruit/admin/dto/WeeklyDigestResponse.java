package com.smartrecruit.admin.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 投递周报（{@code GET /api/admin/application-funnel/weekly-digest}，T60 / E4）。
 *
 * <h3>口径（周报最怕"这数字到底怎么算的"，所以逐条写死在响应里）</h3>
 * <ul>
 *   <li><b>本周</b>：本周一 00:00:00（含）～ 下周一 00:00:00（<b>不含</b>）。
 *       一周的起点是<b>周一</b>（ISO 口径），不是周日。</li>
 *   <li><b>上周</b>：上周一 00:00:00（含）～ 本周一 00:00:00（不含）。</li>
 *   <li><b>时区</b>：JVM 默认时区（GMT+8）。边界日期由 Java 侧算好后传给 SQL，
 *       SQL 只做 {@code >= from AND < to}，不依赖数据库会话时区。</li>
 *   <li><b>新增投递</b>：{@code created_at} 落在区间内。</li>
 *   <li><b>状态变化 / 进面试 / 被拒 / 各档计数</b>：{@code status_changed_at} 落在区间内，
 *       且按<b>当前</b>状态归类。</li>
 *   <li><b>进面试</b>：{@code INTERVIEWING} 或 {@code OFFER}；{@code VIEWED} 不算。</li>
 *   <li><b>转化率（passRate）</b>：进面试数 ÷ 该区间内发生状态变化的条数。
 *       分母<b>不是</b>新增投递数 —— 一条上周创建的投递可能在本周才变状态，
 *       拿新增投递当分母会把分子分母对不上。</li>
 * </ul>
 *
 * <p><b>口径限制（不许藏）</b>：库里没有状态变更流水表，所以本接口给的是
 * "最后一次状态变更发生在这一周"的口径，<b>不是</b>"这一周发生过什么"的完整历史。
 * 一条投递在同一周内改了两次状态，只会被记为最后一次。
 */
@Data
public class WeeklyDigestResponse {

    /** 生成时刻（服务端本地时区）。 */
    private LocalDateTime generatedAt;

    private String timezone;

    /** "本周"的起止（含起不含止）。 */
    private LocalDate thisWeekStart;

    private LocalDate thisWeekEndExclusive;

    /** "上周"的起止（含起不含止）。 */
    private LocalDate lastWeekStart;

    private LocalDate lastWeekEndExclusive;

    /** 本周汇总。 */
    private WeekBucket thisWeek;

    /** 上周汇总。 */
    private WeekBucket lastWeek;

    /** 本周 − 上周 的增减（正数为上升）。 */
    private Delta delta;

    /** 7 档状态的本周 / 上周对照，用于看漏斗结构的变化。 */
    private List<StatusCompare> statusBreakdown = new ArrayList<>();

    /** 口径说明集合，前端可整段作为"数字怎么来的"展示。 */
    private String weekDefinition;

    private String newApplicationDefinition;

    private String interviewReachedDefinition;

    private String conversionDefinition;

    private String attributionNote;

    /** 一周的汇总桶。 */
    @Data
    public static class WeekBucket {

        /** 展示用区间标签，如 {@code 2026-09-21 ~ 2026-09-27}。 */
        private String label;

        private int newApplications;

        private int statusChanged;

        private int interviewReached;

        /** 拿到 offer 的条数（面试及以后的终态之一）。 */
        private int offer;

        private int rejected;

        /** 转化率（面试数 / 状态变化数），保留 1 位小数；分母为 0 时是 0.0。 */
        private BigDecimal passRate;
    }

    /** 本周相对上周的变化量。passRate 是百分点差，其余是条数差。 */
    @Data
    public static class Delta {
        private int newApplications;
        private int statusChanged;
        private int interviewReached;
        private int offer;
        private int rejected;
        private BigDecimal passRate;
    }

    /** 某一档状态的两周对照。 */
    @Data
    public static class StatusCompare {
        private String status;
        private String label;
        private int thisWeek;
        private int lastWeek;
        private int delta;
    }
}
