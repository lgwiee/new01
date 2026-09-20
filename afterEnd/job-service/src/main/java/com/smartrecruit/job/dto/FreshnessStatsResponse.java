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
 * <p>统计口径与库里的 {@code SELECT COUNT(*), MAX(created_at), MIN(created_at) FROM job WHERE status=1}
 * 严格对齐 —— 报告里可以直接拿这两组数字互相验证。
 *
 * <p><b>T43 口径纠正：</b>这里统计的是<b>采集时间</b>（{@code created_at}），不是 {@code updated_at}。
 * 理由：{@code updated_at} 是"行最后被写入的时间"，会被非数据类写入污染（S6 回填只改了两个
 * 字段，就把 159 行刷成当天、让 43 条陈旧数据消失）。而入库对重复职位是"已存在则跳过"，
 * 所以 {@code created_at}（插入即采集时刻）才是"我们什么时候采到这条数据"的唯一正确口径。
 * 字段名跟着口径一起改成了 {@code *CollectedAt} —— 名字不能继续撒谎。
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
     * 说明入库链路没写 created_at —— 这是个<b>信号</b>，不该被悄悄并进某一档。
     * （T43 之前这一档的判据是 updated_at 缺失，现在只看采集时间 created_at。）
     */
    private int unknown;

    /** 按来源分组的新旧情况（T23/P3 引入智联后这里会有第二行） */
    private List<SourceFreshness> bySource;

    /** 全库最早的采集时间（{@code MIN(created_at)}） */
    private LocalDateTime oldestCollectedAt;

    /** 全库最新的采集时间（{@code MAX(created_at)}） */
    private LocalDateTime latestCollectedAt;

    @Data
    public static class SourceFreshness {

        /** 数据来源，如 boss / zhilian */
        private String source;

        private int count;

        /** 该来源最新的采集时间 */
        private LocalDateTime latestCollectedAt;

        /** 该来源最早的采集时间 */
        private LocalDateTime oldestCollectedAt;
    }
}
