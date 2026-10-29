package com.smartrecruit.job.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.job.budget.CrawlBudgetService;
import com.smartrecruit.job.budget.dto.BudgetReconcileMismatch;
import com.smartrecruit.job.service.JobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.ZoneId;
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
     * @param days 天数阈值，默认 7（与 offline_reason 的 {@code not_in_list_7d} 同义）
     * @return {@code {days, candidates, offline}}
     */
    @PostMapping("/offline-stale")
    public Result<Map<String, Object>> offlineStale(
            @RequestParam(name = "days", required = false, defaultValue = "7") int days) {
        Map<String, Object> data = jobService.offlineStaleJobs(days);
        log.info("[internal] 下架扫描完成：{}", data);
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
