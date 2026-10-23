package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 管理端核实队列的顶部统计（T107）：待核实 / 今日新增 / 今日恶意。
 *
 * <p>三个数字的口径写死在这里，避免不同人算出不同的值：
 * <ul>
 *   <li>{@code pending} = {@code status=0} 的记录数（不是"岗位数"：同岗位 3 条待核实算 3 条，
 *       因为管理员要处理的是 3 条待办）；</li>
 *   <li>{@code todayNew} = 今天提交的标注数（{@code created_at >= CURDATE()}，
 *       含今天已被处理的 —— 它衡量的是"今天用户报了多少"，不是"今天还剩多少"）；</li>
 *   <li>{@code todayMalicious} = 今天被判定为恶意的驳回数
 *       （{@code status=2 AND review_note LIKE '%malicious%' AND reviewed_at >= CURDATE()}）。</li>
 * </ul>
 */
@Data
public class OfflineReportStatsResponse {

    /** 待核实记录数。 */
    private long pending;

    /** 今天新增的标注数。 */
    private long todayNew;

    /** 今天判定为恶意的标注数。 */
    private long todayMalicious;

    /** 待核实涉及的岗位数（与 {@code pending} 不同：同一岗位多条只算 1 个）。 */
    private long pendingJobs;

    /** 当前被限制标注的用户数（今日新增统计之外的治理观察项）。 */
    private long bannedUsers;
}
