package com.smartrecruit.job.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.smartrecruit.job.dto.OfflineReportResponse;
import com.smartrecruit.job.dto.OfflineReportRow;
import com.smartrecruit.job.dto.OfflineReportStatsResponse;
import com.smartrecruit.job.dto.OfflineReportStatusResponse;

import java.time.LocalDate;

/**
 * 岗位下架标注（T107）。
 *
 * <p>三块职责，边界刻意分得很清：
 * <ol>
 *   <li><b>用户标注</b>（{@link #report}）：只写 {@code job_offline_report}，<b>绝不改岗位状态</b>
 *       —— 用户点一下就能把岗位从全站摘掉，误伤面太大；</li>
 *   <li><b>管理端核实</b>（{@link #confirmOffline} / {@link #reject} / {@link #ignore}）：
 *       确认下架时<b>复用</b> {@code JobService#updateStatus}（T102 的下架链路），
 *       不新写一套改状态的代码 —— 否则 {@code offline_at} / {@code offline_reason} /
 *       缓存失效 / 投稿人通知这几件事迟早会漏掉一处；</li>
 *   <li><b>行为治理</b>（恶意判定、通知、封禁）：判据全部来自明细表的
 *       {@code reviewed_at}，{@code user_report_stat} 只是计算结果缓存。</li>
 * </ol>
 */
public interface JobOfflineReportService {

    /**
     * 用户提交一条标注。
     *
     * <p>幂等：同一用户对同一岗位重复标注<b>返回既有记录</b>（{@code duplicate=true}），不报错、
     * 也不消耗当天的限额 —— 用户点第二下不该被罚。
     *
     * @throws com.smartrecruit.job.exception.OfflineReportException
     *         岗位不存在（404/800）、岗位已下架（400）、被限制标注（403）、超每日限额（429）
     */
    OfflineReportResponse report(Long jobId, Long userId, String reason);

    /** 详情页入口的初始状态：是否已标注 / 剩余次数 / 是否被封禁。 */
    OfflineReportStatusResponse status(Long jobId, Long userId);

    /** 管理端队列（分页，按"被标注次数 desc, 最早标注时间 asc"排序）。 */
    IPage<OfflineReportRow> page(Integer status, String source, LocalDate from, LocalDate to,
                                 String keyword, int page, int size);

    /** 队列顶部统计。 */
    OfflineReportStatsResponse stats();

    /**
     * 确认下架：走 T102 的 {@code updateStatus(0, "user_report")}，
     * 并把同岗位其它待核实记录一并置为"重复忽略"。
     *
     * @return 处理后的这一行（前端就地刷新，不用整页重载）
     */
    OfflineReportRow confirmOffline(Long reportId, Long adminId, String note);

    /**
     * 驳回（未下架）。
     *
     * @param malicious 是否判定为恶意 —— 会计入连续天数，可能触发通知与封禁
     */
    OfflineReportRow reject(Long reportId, Long adminId, boolean malicious, String note);

    /** 忽略重复：不改变岗位状态，只把这条记录标成"不用再处理"。 */
    OfflineReportRow ignore(Long reportId, Long adminId, String note);

    /** 解除标注封禁（工单明确：申诉不做，但管理员要能手工清掉 {@code banned_until}）。 */
    void unban(Long userId);

    /** 单条记录（管理端操作后回显用；查不到返回 null）。 */
    OfflineReportRow detail(Long reportId);
}
