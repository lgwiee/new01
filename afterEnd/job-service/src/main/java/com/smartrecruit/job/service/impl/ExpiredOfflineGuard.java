package com.smartrecruit.job.service.impl;

import com.smartrecruit.job.mapper.JobMapper;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * T123：把"平台已无此岗位"落成下架状态，<b>同时保证不会把"我们被封"误判成"岗位过期"</b>。
 *
 * <h3>要解决的问题（T122 实测结论）</h3>
 * {@code GET /api/jobs/detail?platform=liepin&job_id=80508611} 返回
 * {@code NOT_FOUND + diagnostics.http_status=404}（真·过期页），而库里这批行仍是
 * {@code status=1}。结果是<b>每轮补 JD 都在撞死号</b>：既白花详情额度，
 * 又让"未找到"这个数字没有出口（永远是损耗，不落库）。
 *
 * <h3>为什么不能"看到 NOT_FOUND 就直接下架"</h3>
 * 因为<b>同一种 NOT_FOUND 有两种完全不同的成因</b>：
 * <ol>
 *   <li>这条岗位真的没了（过期模板 / 404）—— 应该下架；</li>
 *   <li>我们的账号被限流 / 被风控，详情页返回的是挑战页 —— <b>一条都不能下架</b>。
 *       批量下架的后果不是"多几行脏数据"，而是<b>把在招岗位从列表里藏起来</b>，
 *       而且没有"自动恢复上线"的机制（T102 任务2-4 明确不自动恢复）。</li>
 * </ol>
 * 两种成因给的都是 {@code ok=false}，区别只在证据（{@code http_status}）。
 * 所以本类把动作拆成"<b>先收证据、最后统一写</b>"，中间插三道闸：
 *
 * <h3>三道闸（对应工单第 1 条）</h3>
 * <p>先说清"证据"是什么：{@code code=NOT_FOUND} 且（{@code http_status=404}
 * <b>或</b> {@code template=job-expired}）—— 两种形态都实测存在，见
 * {@code JobIngestServiceImpl#isExpiredEvidence} 的注释。除此之外一律不算。
 * <ol>
 *   <li><b>连续 2 条不同 id 才算数</b>：单条 404 不足以动 status（可能是链接形态变了、
 *       可能是这条被人手工改过 URL）。注意"不同 id"是靠 {@link Set} 保证的 ——
 *       同一个 id 在一批里重复出现不会凑成 2；</li>
 *   <li><b>每满 {@code probeEvery} 条做一次对照探测</b>：拿一条"已知活着"的岗位去探，
 *       它也 404 就说明是<b>我们这边</b>的问题（被封 / 限流 / 采集端故障）→ 整批放弃；</li>
 *   <li><b>批内只累积、最后统一 UPDATE</b>：abort 就一条都不写。这条是硬要求 ——
 *       已经写进库的下架没有"回滚"语义（改回 status=1 等于把死号放回列表）。</li>
 * </ol>
 *
 * <h3>为什么探测"每 5 条一次"而不是每条都探</h3>
 * 探测本身是一次真实详情请求（猎聘 3~5s + 一次对方站点的请求）。
 * 每条都探等于把详情额度翻倍，而"封禁"这件事的特点是<b>一旦发生就持续</b>，
 * 5 条一次已经能在 5 条之内发现异常（最坏损失 5 条待标记，且它们<b>一条都没写库</b>）。
 *
 * <h3>线程模型</h3>
 * 一个批次一个实例，只在回填的<b>单线程</b>执行器里用（{@code runDirectDetails}），
 * 所以不加锁。别把它做成 Bean 复用 —— 那会让上一批的"连续段"漏进下一批。
 */
@Slf4j
final class ExpiredOfflineGuard {

    /** 下架原因。与 {@code detail_404} / {@code not_in_list_7d} 并列，便于在数据质量里分类统计。 */
    static final String REASON_JOB_EXPIRED = "job_expired";

    /** 连续多少条<b>不同 id</b> 的 NOT_FOUND 才允许标记（工单：2）。 */
    private static final int MIN_RUN = 2;

    /** 对照探测：拿一条已知活着的岗位去取详情。 */
    interface Probe {

        /**
         * 挑一条"已知活着"的岗位 id（库里找得到、且最近成功采到过 JD）。
         *
         * @return null = 挑不出来 —— 调用方必须据此放弃标记，而不是默认活着
         */
        String pickKnownLive();

        /**
         * 真去取一次详情。
         *
         * @return true = 还活着（拿到了正文）；false = 连它都判 NOT_FOUND / 请求失败
         */
        boolean isAlive(String jobId);
    }

    private final JobMapper jobMapper;
    /** 每累积多少条候选做一次对照探测（工单：5）。 */
    private final int probeEvery;
    private final String forcedProbeJobId;
    private final String platform;

    /** 当前"连续 NOT_FOUND"段里的所有 id（判门槛用）。 */
    private final Set<Long> runIds = new LinkedHashSet<>();

    /** 当前段里"带硬证据"的候选（id → 明细用的人话原因）。 */
    private final Map<Long, String> runCandidates = new LinkedHashMap<>();

    /** 已达门槛、等待统一写库的候选。顺序 = 首次被判过期的顺序。 */
    private final Map<Long, String> eligible = new LinkedHashMap<>();

    /**
     * "有硬证据、但连续段被一条活岗位（或别的结果）打断了"的候选。
     *
     * <p>为什么要单独收集而不是直接丢掉：它们在明细里必须出现（否则恒等式对不上），
     * 而且理由要写清"看到了过期页，但前后没连成 2 条"—— 这是运维判断
     * "这条到底该不该下架"的唯一线索。丢掉等于让证据消失。
     */
    private final Map<Long, String> dropped = new LinkedHashMap<>();

    /** 本批里最近一次成功取到详情的岗位 id —— 比查库更贴近当下，优先拿它当对照。 */
    private String lastAliveJobId;

    /**
     * @param jobMapper         写库用
     * @param platform          平台键（只用于日志）
     * @param probeEvery        每累积多少条做一次对照探测；&lt;=0 时退回 5
     * @param forcedProbeJobId  强制指定的对照岗位 id（空 = 按"批内成功过 → 库里挑"取）。
     *                          这个开关只为<b>反例验收</b>存在：把对照指向一个已知过期的 id，
     *                          整批就必须 abort 且 0 行被标记 —— 否则"防守生效"只是注释里的一句话。
     */
    ExpiredOfflineGuard(JobMapper jobMapper, String platform, int probeEvery, String forcedProbeJobId) {
        this.jobMapper = jobMapper;
        this.platform = platform;
        this.probeEvery = probeEvery <= 0 ? 5 : probeEvery;
        this.forcedProbeJobId = forcedProbeJobId == null ? "" : forcedProbeJobId.trim();
    }

    // ---------- 收证据 ----------

    /**
     * 一条 NOT_FOUND。
     *
     * @param id           岗位 id
     * @param reason       写进明细的人话原因（含 HTTP 状态）
     * @param hardEvidence true = 采集端给了可落库的结构化证据
     *                     （HTTP 404 或 template=job-expired，判定见
     *                     {@code JobIngestServiceImpl#isExpiredEvidence}）
     */
    void onNotFound(Long id, String reason, boolean hardEvidence) {
        if (id == null) {
            return;
        }
        runIds.add(id);
        if (hardEvidence) {
            runCandidates.put(id, reason);
        }
        // 门槛：本段出现过 >=2 个不同 id 之后，本段的候选（含第一条）全部转为"可标记"。
        // 为什么连第一条一起转：工单要求的是"连续 2 条都是 NOT_FOUND 才允许标记"，
        // 第二条成立时第一条的误判风险已经由这个上下文消除了。
        if (runIds.size() >= MIN_RUN && !runCandidates.isEmpty()) {
            eligible.putAll(runCandidates);
            runCandidates.clear();
        }
    }

    /** 一条成功取到正文的：连续段清零，并记下"这条是活的"用作对照。 */
    void onAlive(Long id, String jobId) {
        resetRun();
        if (jobId != null && !jobId.isBlank()) {
            lastAliveJobId = jobId;
        }
    }

    /** 一条"既不是 NOT_FOUND、也没成功"的（正文不合格 / 请求失败）：连续段清零，不入候选。 */
    void onOtherOutcome() {
        resetRun();
    }

    private void resetRun() {
        // 断开时把没晋级的那几条挪进 dropped，**不能直接清掉** ——
        // 它们是"看到过 404 但没连成 2 条"的证据，明细里要留着让人判断。
        runCandidates.forEach((id, reason) -> {
            if (!eligible.containsKey(id)) {
                dropped.put(id, reason);
            }
        });
        runIds.clear();
        runCandidates.clear();
    }

    /** 已累积多少条待标记（仅用于日志与测试断言）。 */
    int eligibleCount() {
        return eligible.size();
    }

    /**
     * 收尾：把"有 404 证据、但连续段始终没到 2 条"的候选交出来，由调用方按 notFound 记账。
     *
     * <p>为什么必须有这一步：这类岗位的明细<b>不能凭空消失</b>。它们既没被标记下架
     * （不满足门槛），也没进过任何计数（进候选时被延迟记账了）—— 不管的话，
     * {@code requested} 会比 {@code updated+skipped+notFound+failed+offline} 大，
     * 而恒等式一旦对不上，验收时根本分不清是"少标了几条"还是"漏算了几条"。
     *
     * <p>已经进 {@code eligible} 的 id 会被过滤掉（同一批里重复出现时可能两边都有）。
     */
    Map<Long, String> discardWeakCandidates() {
        resetRun();
        Map<Long, String> weak = new LinkedHashMap<>(dropped);
        dropped.clear();
        return weak;
    }

    /**
     * 收尾：把已达门槛、但**始终没机会写库**的候选交出来（批次被风控/异常打断时用）。
     *
     * <p>为什么必须有这一步：2026-10-26 实测暴露过这个洞 —— 一批 10 条里前 7 条是死号
     * （进候选、延迟记账），第 9 条撞 429 整批中止。结果明细里只剩 2 条，
     * 另外 7 条<b>既不在 offline 也不在 notFound 里</b>，凭空消失。
     * 管理员看到"已处理 2/10"会以为是没轮到，实际是跑过了但记账被跳过了。
     *
     * <p>它们确实没被下架（守卫生效），所以交出去之后一律按 notFound 记账。
     */
    Map<Long, String> discardEligible() {
        Map<Long, String> rest = new LinkedHashMap<>(eligible);
        eligible.clear();
        return rest;
    }

    // ---------- 统一写库 ----------

    /**
     * 探测通过就一次性写库，否则一条都不写。
     *
     * @param probe     对照探测（由调用方实现，因为它要打网络 + 计 detailCalls + 走间隔器）
     * @param offlineAt 同批统一的下架时刻
     * @return 结果；{@code aborted=true} 时调用方必须把候选按 notFound 记账并中止整批
     */
    FlushResult flush(Probe probe, LocalDateTime offlineAt) {
        if (eligible.isEmpty()) {
            return FlushResult.nothing();
        }
        List<Long> ids = new ArrayList<>(eligible.keySet());
        int probes = 0;
        for (int i = probeEvery; i <= ids.size(); i += probeEvery) {
            String probeId = pickProbeId(probe);
            if (probeId == null) {
                // 挑不出对照 ⇒ 无法证明"不是被封"。这种时候宁可一条都不标记：
                // 少标 5 条最多是"下一批再标"，误标 5 条是"在招岗位消失且不会自动回来"。
                return FlushResult.abort("找不到一条已知存活的对照岗位（平台 " + platform
                        + " 还没有成功采到过 JD 的在招行），无法证明不是被封 → 本批一条都不标记");
            }
            probes++;
            if (!probe.isAlive(probeId)) {
                return FlushResult.abort("对照探测：库里的在招岗位 " + probeId
                        + " 也判为 NOT_FOUND/取不到 —— 说明问题在我们这边（风控或采集端异常），"
                        + "不是这些岗位过期 → 本批一条都不标记");
            }
            log.info("[T123] 对照探测通过：{} 仍可正常取详情（本批待标记 {}/{}，第 {} 次探测）",
                    probeId, i, ids.size(), probes);
        }

        int rows = jobMapper.offlineExpiredBatch(ids, offlineAt, REASON_JOB_EXPIRED);
        log.info("[T123] 已标记下架 {} 条（原因 {}，影响 {} 行，对照探测 {} 次）：{}",
                ids.size(), REASON_JOB_EXPIRED, rows, probes, ids);
        if (rows != ids.size()) {
            // 少写的行是被别处先下架了（WHERE status=1 挡住），不是失败。
            // 记一条日志是为了"数字对不上"时能立刻自证，而不用去翻 binlog。
            log.info("[T123] 其中 {} 行在标记前已非在招状态（未重复计数）", ids.size() - rows);
        }
        Map<Long, String> reasons = new LinkedHashMap<>(eligible);
        eligible.clear();
        return new FlushResult(false, null, rows, reasons);
    }

    private String pickProbeId(Probe probe) {
        if (!forcedProbeJobId.isEmpty()) {
            return forcedProbeJobId;
        }
        if (lastAliveJobId != null) {
            return lastAliveJobId;
        }
        return probe.pickKnownLive();
    }

    /**
     * 写库结果。
     *
     * @param aborted      true = 防守生效，<b>一行都没写</b>，调用方必须中止整批
     * @param abortReason  中止原因（要原样进 note，让管理员一眼看出是防守拦下的）
     * @param markedRows   实际受影响行数（仅 aborted=false 时有意义）
     * @param marked       被标记的 id → 原因（回填逐条明细）
     */
    record FlushResult(boolean aborted, String abortReason, int markedRows, Map<Long, String> marked) {

        static FlushResult nothing() {
            return new FlushResult(false, null, 0, Map.of());
        }

        static FlushResult abort(String reason) {
            return new FlushResult(true, reason, 0, Map.of());
        }
    }
}
