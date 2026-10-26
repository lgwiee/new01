package com.smartrecruit.job.service;

import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.dto.IngestResponse;
import com.smartrecruit.job.dto.JdBackfillRequest;
import com.smartrecruit.job.dto.JdBackfillResponse;
import com.smartrecruit.job.dto.JdBackfillSubmitResponse;
import com.smartrecruit.job.dto.JdBackfillTaskStatus;

/**
 * 岗位采集入库服务：调用 Python 采集端抓取职位，去重后写入 job / job_skill / spider_log。
 */
public interface JobIngestService {

    /**
     * 采集（或导入）一批岗位。
     *
     * <p>T112 起，命中去重的老岗位<b>不再是纯粹的"跳过"</b>：若本次带了 JD 而库里那行没有，
     * 只补 {@code jd_text / jd_source / last_seen_at} 三列，并计入
     * {@link IngestResponse#getBackfilled()}。返回结构与老调用方保持兼容（只多一个字段）。
     */
    IngestResponse ingest(IngestRequest request);

    /**
     * T112/B：存量 JD 批量回填（管理端一次性运维动作）—— <b>同步</b>版本。
     *
     * <p><b>与 {@link #ingest} 的分工</b>：{@code ingest} 是日常路径 —— 只要采集还在跑，
     * 老岗位的 JD 会随着重采被逐步补上；本方法只解决"现在就要补一批"的需求
     * （验收、答辩演示、某个来源长期没被重采）。
     *
     * <p><b>三条硬约束</b>：
     * <ul>
     *   <li><b>串行</b>：详情请求逐条发，两条之间随机等 15~25s。并发会让 BOSS 详情
     *       直接吃软限流（code 35/36），不是重试就能恢复的；</li>
     *   <li><b>幂等</b>：只写 {@code jd_text / jd_source}，<b>不产生新行</b>、
     *       不写 {@code spider_log}、不覆盖已有 JD，重复调用结果一致；</li>
     *   <li><b>不刷 last_seen_at</b>：B 是"专门补一条老岗位的正文"，不等于"这条还在招"
     *       —— 顺手刷新会让下架扫描永远扫不到它（详见 {@code JobMapper#backfillJdById}）。</li>
     * </ul>
     *
     * <p><b>T113 起请优先用 {@link #submitBackfillJd}。</b> 本方法保留两个用途：
     * 一是脚本/复验要"一次拿到最终结果"，二是异步链路的对账基准
     * （两条入口共用同一份编排与计数实现，结果必然一致）。
     *
     * @param request 二选一：{@code jobIds} 或 {@code source + limit + onlyMissing}
     * @return {@code requested == updated + skipped + notFound + failed}
     * @throws IllegalArgumentException 入参缺失（既没给 jobIds 也没给 source）
     */
    JdBackfillResponse backfillJd(JdBackfillRequest request);

    /**
     * T113：受理一个回填任务，<b>立即返回</b>，采集在后台单线程里跑。
     *
     * <p>提交时只做一次 DB 取数（毫秒级），所以回执里的 {@code total} 是准的，
     * 发起任何采集之前的耗时与岗位条数无关。
     *
     * <p><b>重复提交是安全的</b>：任务排队而不是并发（执行器只有一个线程），
     * 而且任务本身幂等（已有 JD 的行一律 skipped）。所以"点了两次"不会写坏数据，
     * 只会在队列里多一个注定全是 skipped 的任务。
     *
     * @return {@code {taskId, total, status:"running", pollUrl}}
     * @throws IllegalArgumentException 入参缺失（同 {@link #backfillJd}）
     */
    JdBackfillSubmitResponse submitBackfillJd(JdBackfillRequest request);

    /**
     * T113：查任务进度。
     *
     * @param taskId {@link #submitBackfillJd} 返回的 id
     * @return 当前快照；<b>null</b> = 任务不存在或已被淘汰（调用方回 404）
     */
    JdBackfillTaskStatus getBackfillTask(String taskId);
}
