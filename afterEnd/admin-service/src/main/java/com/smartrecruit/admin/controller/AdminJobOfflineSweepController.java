package com.smartrecruit.admin.controller;

import com.smartrecruit.admin.client.JobFeignClient;
import com.smartrecruit.common.audit.annotation.AuditAction;
import com.smartrecruit.common.result.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 管理端「僵尸岗下架扫描」入口（T162）：<b>先预览，再执行，越过护栏要显式 force</b>。
 *
 * <h3>这一单要解决的问题</h3>
 * 下架机制 {@code JobOfflineSweeper → /internal/job/offline-stale} 早就存在（T102），
 * 但从没成功跑过 —— 库里 {@code offline_reason='not_in_list_7d'} 的行数是 0，
 * 因为 cron 定在 03:30，而这台机器那时通常没开。于是它成了一件"看起来有、实际没有"的能力。
 *
 * <p>而 2026-10-29 之后采集停了，按 {@code days=7} 扫一次会命中 <b>1565 / 1637 = 95.6%</b>
 * 的在招岗位 —— 这时候把它"修好"（改成能手动跑）反而是最危险的动作。
 * 所以本单交付的顺序是：<b>先给只读预览，再给比例护栏，最后才给手动入口</b>。
 *
 * <h3>为什么挂在 admin-service</h3>
 * 路径在 {@code /api/admin/**} 下，网关只把它路由到 admin-service，且那边的
 * {@code AdminOnlyAuthFilter} 对整段做了 role=1 校验 —— 鉴权是"天然被覆盖"的，
 * 不需要新增规则（与 {@code AdminJobBackfillController} 同一套理由）。
 * 真正的判定与写库仍在 job-service，本类只转发。
 *
 * <h3>为什么拒绝要翻成真 HTTP 409</h3>
 * 内部那一跳（admin → job）是 HTTP 200 + body.code=409，因为 Feign 见到非 2xx 会先抛异常，
 * 把 body 里那组数字吃掉。但到了<b>对外</b>这一层，同值翻成真 409 更不容易被误读：
 * 前端、curl、监控都能不解析 body 就看出"这次没执行"。两侧的 code 都是 409，不冲突。
 *
 * <h3>审计日志在哪</h3>
 * 在 <b>job-service</b>（{@code JobServiceImpl#offlineStaleJobs}），不在本类 ——
 * 因为 cron 与 manual 两条路都要留痕，而它们唯一的公共点是那一个方法。
 * 本类若也打一条，同一件事就会在日志里出现两遍，排查时反而要先去重。
 *
 * <h3>T163：{@code days} 的默认值 7 → 30（四个入口一起改，只留一套默认）</h3>
 * 同一层的默认值原来有两套：{@code application.yaml} 的
 * {@code app.job.offline-sweep.days}（定时任务用）与这里的
 * {@code defaultValue = "7"}（手动调用用）。于是"同一天、同一件事，定时任务和手动点一下
 * 得到两个答案"，而人只会记住自己看到的那个。
 *
 * <p>取 30 的理由（与 yaml 里那三行同一句）：<b>一天只能刷 ~120 条僵尸岗，7 天必然误伤</b>。
 * 实测只拉列表确实能刷新 {@code last_seen_at}，但每页 15 条只命中 1~3 条僵尸岗，
 * 60 列表页/天 ≈ 一天覆盖 ~120 条，清完 1500+ 条要 13 天 —— 在这种采集强度下，
 * "7 天没被看到"里绝大多数是<b>还没轮到</b>，不是"岗位没了"。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/jobs")
@RequiredArgsConstructor
public class AdminJobOfflineSweepController {

    private final JobFeignClient jobFeignClient;

    /**
     * 只读预览：这一轮会命中多少条、占在招的多少、各平台怎么分、样本长什么样。
     *
     * <p>返回 {@code {days, candidates, totalActive, ratio, bySource, sample, maxRatio, wouldBeRejected}}。
     * <b>不写库、不动缓存</b>（job-service 侧一个写操作都没有），所以可以反复调。
     *
     * <p>为什么值得单开一个端点而不是"直接跑一下看看结果"：跑一下的结果是不可逆的
     * —— 下架没有自动恢复，藏错了只能人去库里捞。预览是唯一能"先看后做"的手段。
     */
    @PostMapping("/offline-sweep/preview")
    public Result<Map<String, Object>> preview(
            @RequestParam(name = "days", required = false, defaultValue = "30") int days) {
        return jobFeignClient.offlineStalePreview(days);
    }

    /**
     * 真实执行一次下架扫描。
     *
     * <p>{@code force=false}（默认）时，若候选占在招比例超过
     * {@code app.job.offline-sweep.max-ratio}（默认 0.3），<b>拒绝执行</b>并回 <b>409</b>，
     * 文案形如「候选 1565 / 在招 1637 = 95.6%，超过阈值 30%」。
     *
     * <p><b>默认值必须是 false</b>：这个参数是"绕过安全闸"的钥匙。
     * 若默认 true，忘记传参就等于默认强拆，护栏会在第一次被调用时形同虚设。
     *
     * <p>成功时返回 job-service 的原样结果：
     * {@code {days, candidates, totalActive, ratio, offline, force, trigger, batchLimit, remaining}}。
     * 注意 {@code candidates} 是全量候选、{@code offline} 是这一轮实际改的行数 ——
     * 单轮上限 {@code STALE_BATCH_LIMIT=500}，所以差额要看 {@code remaining}，不是漏更新。
     */
    @AuditAction(action = "OFFLINE_SWEEP", level = "D", target = "JOB")
    @PostMapping("/offline-sweep")
    public ResponseEntity<Result<Map<String, Object>>> sweep(
            @RequestParam(name = "days", required = false, defaultValue = "30") int days,
            @RequestParam(name = "force", required = false, defaultValue = "false") boolean force) {
        // trigger 固定 manual：能从 HTTP 打进来的只有人（cron 走 JobOfflineSweeper，那边传 cron）。
        Result<Map<String, Object>> result = jobFeignClient.offlineStale(days, force, "manual");

        if (result != null && Integer.valueOf(409).equals(result.getCode())) {
            // 原样透传 body：message 里是那句带数字的拒绝文案，data 里是同一组原始数字。
            // 不在本类重新拼消息 —— 口径只应有一处（job-service 的 buildRejectMessage）。
            return ResponseEntity.status(HttpStatus.CONFLICT).body(result);
        }
        return ResponseEntity.ok(result);
    }
}
