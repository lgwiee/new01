package com.smartrecruit.match.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 投递流水线健康检查报告（{@code GET /api/application/health}）。
 *
 * <p>四类问题各自独立成段，<b>每段都带让人能直接去修的信息</b>
 * （哪几条 id、哪个岗位、卡了多少天或时间线早了多少天），而不是只回一个布尔值：
 * 报告的价值在于"看完就知道该动哪一条"。
 */
@Data
public class ApplicationHealthReport {

    /** 报告生成时间。 */
    private LocalDateTime checkedAt;

    /** 扫描范围：当前登录用户。 */
    private Long userId;

    private int total;

    /** 整体是否健康（四类问题都为 0 才是 true）。 */
    private boolean healthy;

    // ---- 1. 同岗位重复投递 ----
    /** 同岗位存在多行的分组数。 */
    private int duplicateCount;

    private List<DuplicateGroup> duplicates = new ArrayList<>();

    // ---- 2. 状态非法值 ----
    /** status 不在 7 个合法码里的行数（正常应为 0，非 0 说明有数据绕过接口写进来了）。 */
    private int illegalStatusCount;

    private List<IllegalStatusRow> illegalStatuses = new ArrayList<>();

    // ---- 3. 长时间无更新 ----
    /** 判"超期"的天数阈值，默认 14 天。 */
    private int staleThresholdDays;

    /** 卡住的行数（不含终态 —— 已 offer / 已拒绝 / 已忽略不算"卡住"）。 */
    private int staleCount;

    private List<StaleRow> stale = new ArrayList<>();

    // ---- 4. 时间线倒置 ----
    /** status_changed_at 早于 created_at 的行数。 */
    private int changedBeforeCreatedCount;

    private List<TimestampOrderRow> changedBeforeCreated = new ArrayList<>();

    /** applied_at 非空且早于 created_at 的行数。 */
    private int appliedBeforeCreatedCount;

    private List<TimestampOrderRow> appliedBeforeCreated = new ArrayList<>();

    /** 一句话结论，直接给页面当提示用。 */
    private String summary;

    /** 同岗位重复投递的一组。 */
    @Data
    public static class DuplicateGroup {
        private Long jobId;
        private String jobTitle;
        private int occurrences;
        /** 涉及的行 id，升序。 */
        private List<Long> applicationIds = new ArrayList<>();
        /** 这些行当前的状态码（可能各不相同）。 */
        private List<String> statuses = new ArrayList<>();
    }

    /** 状态码非法的一行。 */
    @Data
    public static class IllegalStatusRow {
        private Long applicationId;
        private Long jobId;
        /** 库里那个认不出来的原值。 */
        private String status;
    }

    /** 卡住的一行。 */
    @Data
    public static class StaleRow {
        private Long applicationId;
        private Long jobId;
        private String jobTitle;
        private String status;
        private String statusLabel;
        private LocalDateTime statusChangedAt;
        private long daysSinceUpdate;
    }

    /** 时间线倒置的一行；issueType 明确区分状态变更与实际投递两种问题。 */
    @Data
    public static class TimestampOrderRow {
        private String issueType;
        private String issueLabel;
        private Long applicationId;
        private Long jobId;
        private String jobTitle;
        private String status;
        private String statusLabel;
        private LocalDateTime createdAt;
        private LocalDateTime appliedAt;
        private LocalDateTime statusChangedAt;
        private long daysBeforeCreated;
    }
}
