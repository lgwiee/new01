package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 「已受理」回执（T113 异步化）。
 *
 * <p>POST 立即返回这个对象（HTTP 202），耗时与岗位条数<b>无关</b>：
 * 提交时只做一次 DB 取数（选出要补哪几条），不发起任何采集。
 *
 * <h3>为什么带上 {@code total}</h3>
 * 前端拿到的第一帧就要能显示「已完成 0/5」。如果只回 taskId，页面得先轮询一次
 * 才知道分母，第一秒的进度条是空的 —— 而这恰恰是"到底有没有受理"最需要确认的时刻。
 */
@Data
public class JdBackfillSubmitResponse {

    /** 任务 id（UUID）。用它去 {@code GET .../backfill-jd/{taskId}} 查进度。 */
    private String taskId;

    /** 本批选中的岗位条数（分母）。 */
    private Integer total;

    /** 恒为 {@code running}：受理即开工。 */
    private String status;

    /**
     * 相对查询路径。前端不用自己拼，也不怕以后路径改版。
     *
     * <p>给的是 job-service 的路径（{@code /api/job/admin/jobs/backfill-jd/{taskId}}），
     * 因为 admin-service 是等值转发，同一个 taskId 在两边都能查。
     */
    private String pollUrl;

    /** 给人看的说明（例如"任务已排队，前一个任务还在跑"）。 */
    private String note;
}
