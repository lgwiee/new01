package com.smartrecruit.job.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.job.budget.CrawlBudgetService;
import com.smartrecruit.job.budget.dto.BudgetReconcileMismatch;
import com.smartrecruit.job.exception.OfflineSweepGuardException;
import com.smartrecruit.job.service.JobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * <b>服务内部</b>的岗位运维接口（T102），只给 admin-service 的定时任务调用。
 *
 * <h3>为什么单独开一个 /internal 控制器</h3>
 * job-service 自己<b>没有</b> {@code @Scheduled}：本服务的 {@code /api/**} 全部挂在
 * {@code LoginRequiredAuthFilter} 后面，后台线程没有请求上下文、拿不到 token
 * （这条约束写在 {@code SecurityConfig} 的注释里，T68/§B 定的）。
 * 而"每天扫一遍 7 天没出现的岗位"是纯运维动作，硬塞进请求链路会很别扭。
 *
 * <p>所以调度放 admin-service（那边已有 {@code @EnableScheduling} + CollectorWatchdog 的先例），
 * 本服务只提供"执行"这一步。两边通过 Feign 直连（服务名 job-service），不带用户 token。
 *
 * <h3>暴露面</h3>
 * 路径在 {@code /internal/**}，<b>不在网关的路由表里</b>（网关只转发 /api/job 等），
 * 且本服务 T51 起只监听 127.0.0.1 —— 外部打不到。这与 user-service 的
 * {@code InternalAiController} 是同一套设计。
 *
 * <h3>为什么不做成 admin-only 的 /api/job/** 端点</h3>
 * 管理员 token 只有 7 天，写进定时任务的配置里就要考虑续期；
 * 而这个端点的语义本来就是"服务间的内部动作"，不该绑到某个人身上。
 *
 * <h3>T163：{@code days} 的默认值 7 → 30</h3>
 * 与 admin-service 侧同为 30，四个入口（本类两个 + {@code AdminJobOfflineSweepController}
 * 两个）一起改 —— 原来 yaml 里定时任务用 30、手动调用用 7，同一天两个答案。
 *
 * <p>理由一句话：<b>一天只能刷 ~120 条僵尸岗，7 天必然误伤</b>。只拉列表确实能刷新
 * {@code last_seen_at}，但每页 15 条只命中 1~3 条僵尸岗，60 列表页/天 ≈ 覆盖 ~120 条，
 * 清完 1500+ 条要 13 天 —— "7 天没被看到"里绝大多数是<b>还没轮到</b>，不是"岗位没了"。
 */
@Slf4j
@RestController
@RequestMapping("/internal/job")
@RequiredArgsConstructor
public class InternalJobController {

    private final JobService jobService;
    private final CrawlBudgetService crawlBudgetService;

    /**
     * 把超过 {@code days} 天没被看到过的在招岗位标记为下架。
     *
     * <p>幂等：只处理 {@code status=1} 的行，重复调用不会重复计数。
     *
     * <p><b>T162：本端点现在带比例护栏</b>。候选占在招比例超过
     * {@code app.job.offline-sweep.max-ratio} 时返回 <b>body.code=409</b>：
     * 文案里写明「候选 X / 在招 Y = Z%，超过阈值 W%」，{@code data} 里同时给出这组原始数字
     * （调用方要落审计日志，只有一句人话是不够取的）。
     *
     * <p><b>HTTP 仍是 200 而不是 409</b>：项目主口径是「HTTP 200 + body.code」
     * （见 {@code OfflineReportException} 的注释）。这里若回真 409，
     * Feign 会先抛 {@code FeignException} 再谈 body，调用方拿不到那份数字 ——
     * 而"被拒绝"最需要的恰恰是数字。真 HTTP 409 由管理端入口那一层翻出去。
     *
     * @param days    天数阈值，默认 30（T163：原为 7；理由见类注释末节 —— 一天只能刷
     *                ~120 条僵尸岗，7 天阈值必然误伤）。{@code offline_reason} 的取值
     *                {@code not_in_list_7d} 是**历史命名**，不随阈值改（改它等于让
     *                已下架的 1565 条历史行失去可解释性）
     * @param force   true = 越过比例护栏。默认 false：默认行为必须是"安全的那一个"
     * @param trigger 触发方式（{@code cron} / {@code manual}），只进审计日志
     * @return {@code {days, candidates, totalActive, ratio, offline, force, trigger, batchLimit, remaining}}
     */
    @PostMapping("/offline-stale")
    public Result<Map<String, Object>> offlineStale(
            @RequestParam(name = "days", required = false, defaultValue = "30") int days,
            @RequestParam(name = "force", required = false, defaultValue = "false") boolean force,
            @RequestParam(name = "trigger", required = false, defaultValue = "manual") String trigger) {
        try {
            Map<String, Object> data = jobService.offlineStaleJobs(days, force, trigger);
            return Result.success(data);
        } catch (OfflineSweepGuardException e) {
            // data 带全，便于调用方把同一组数字写进自己的审计日志。
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("days", e.getDays());
            detail.put("candidates", e.getCandidates());
            detail.put("totalActive", e.getTotalActive());
            detail.put("ratio", e.getRatio());
            detail.put("maxRatio", e.getThreshold());
            detail.put("offline", 0);
            detail.put("force", force);
            detail.put("trigger", trigger);
            detail.put("rejected", true);
            Result<Map<String, Object>> rejected = new Result<>(409, e.getMessage(), detail);
            log.warn("[internal] 下架扫描被护栏拒绝：{}", e.getMessage());
            return rejected;
        }
    }

    /**
     * T162：下架扫描<b>只读预览</b>（dry-run）。
     *
     * <p>返回 {@code {days, candidates, totalActive, ratio, bySource, sample, maxRatio, wouldBeRejected}}。
     * <b>不写库、不动缓存</b> —— 它存在的全部意义是"让人先看一眼再决定要不要真跑"。
     *
     * <p>对外路径是管理端的 {@code POST /api/admin/jobs/offline-sweep/preview}；
     * 本端点不直接暴露（{@code /internal/**} 不在网关路由表、job-service 只监听 127.0.0.1）。
     *
     * <p>注意 <b>POST 而不是 GET</b>：不是因为会写，而是它与真跑共用同一段请求形态，
     * 前端把 {@code /offline-sweep} 改成 {@code /offline-sweep/preview} 就能预览，
     * 不会出现"预览用 GET、执行用 POST"两套参数解析。
     */
    @PostMapping("/offline-stale/preview")
    public Result<Map<String, Object>> previewOfflineStale(
            @RequestParam(name = "days", required = false, defaultValue = "30") int days) {
        Map<String, Object> data = jobService.previewOfflineSweep(days);
        log.info("[internal] 下架扫描预览（只读）：{}", data);
        return Result.success(data);
    }

    /**
     * 只读核对某日采集额度账本（决策 1·每日对账）。
     *
     * <p>为什么放这里而不是 {@code @Scheduled}：本服务此前<b>没有任何定时任务</b>
     * （见 SecurityConfig 的约束），调度由 admin-service 的
     * {@code CrawlBudgetReconcileScheduler} 触发，本服务只提供"执行"这一步。
     *
     * <p>只读：不写任何数据，仅对比账本与预占单汇总、找出悬挂预占单；
     * 发现差集由本服务打 WARN（账本归 job-service，告警也归它），并返回差集列表。
     *
     * @param date 归属日（YYYY-MM-DD），缺省为今天（按 {@code Asia/Shanghai}，与额度配置一致）
     * @return 差集列表（无漂移时为空）
     */
    @PostMapping("/budget/reconcile")
    public Result<List<BudgetReconcileMismatch>> reconcile(
            @RequestParam(name = "date", required = false) String date) {
        LocalDate d = (date == null || date.isBlank())
                ? LocalDate.now(ZoneId.of("Asia/Shanghai"))
                : LocalDate.parse(date);
        List<BudgetReconcileMismatch> mismatches = crawlBudgetService.reconcile(d);
        log.info("[internal] 额度对账完成：date={}，漂移 {} 处", d, mismatches.size());
        return Result.success(mismatches);
    }
}
