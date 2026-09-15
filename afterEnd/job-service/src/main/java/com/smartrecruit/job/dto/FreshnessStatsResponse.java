package com.smartrecruit.job.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * T23 / P0 数据新鲜度统计。
 *
 * <p>为什么需要这个接口：答辩和招聘会上一定会被问"你这些数据是什么时候的"，
 * 而这个问题在 T23 之前只能回答"我查一下数据库"。把它做成接口，
 * 是为了让"数据有多旧"成为系统<b>自己能说出来的事实</b>，而不是开发者口头保证。
 *
 * <p>统计口径与库里的 {@code SELECT COUNT(*), MAX(updated_at), MIN(updated_at) FROM job WHERE status=1}
 * 严格对齐 —— 报告里可以直接拿这两组数字互相验证。
 */
@Data
public class FreshnessStatsResponse {

    /** 参与统计的在招岗位数（status = 1） */
    private int total;

    /** ≤3 天 */
    private int fresh;

    /** 4–7 天 */
    private int aging;

    /** 8–30 天 */
    private int stale;

    /** >30 天 */
    private int veryStale;

    /**
     * 两个时间都取不到、无法计算天数的条数。
     *
     * <p>正常情况下应该是 0。它单独列出来是因为：如果哪天它突然不是 0 了，
     * 说明入库链路没写 updated_at —— 这是个<b>信号</b>，不该被悄悄并进某一档。
     */
    private int unknown;

    /** 按来源分组的新旧情况（T23/P3 引入智联后这里会有第二行） */
    private List<SourceFreshness> bySource;

    /** 全库最早的更新时间 */
    private LocalDateTime oldestUpdatedAt;

    /** 全库最新的更新时间 */
    private LocalDateTime latestUpdatedAt;

    @Data
    public static class SourceFreshness {

        /** 数据来源，如 boss / zhilian */
        private String source;

        private int count;

        private LocalDateTime latestUpdatedAt;

        private LocalDateTime oldestUpdatedAt;
    }
}
