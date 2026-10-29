package com.smartrecruit.admin.task;

import com.smartrecruit.admin.client.JobFeignClient;
import com.smartrecruit.common.result.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 每日采集额度账本对账（决策 1·每日对账）。
 *
 * <h3>为什么调度在 admin-service，核对逻辑在 job-service</h3>
 * 额度账本（{@code crawl_daily_budget} / {@code crawl_page_reservation}）归 job-service 管，
 * 所以"怎么核对"是 job-service 的 {@code CrawlBudgetService#reconcile}；
 * 但本服务此前<b>没有任何 {@code @Scheduled}</b>（见 SecurityConfig 的刻意约束），
 * 调度只能放在 admin-service（那边已有 {@code @EnableScheduling} + {@code CollectorWatchdog} 的先例）。
 * 两边通过 Feign 直连（服务名 job-service），不带用户 token。
 *
 * <h3>校验了什么</h3>
 * 见 {@code CrawlBudgetServiceImpl#reconcile}：对比账本 used 与"预占单汇总"、
 * 找出悬挂（长时间未结算）的预占单。发现差集时 job-service 会打 WARN，
 * 本调度再把"有几处"汇总出来，方便一眼看到"今天账平不平"。
 *
 * <h3>怎么关掉</h3>
 * {@code app.job.budget-reconcile.enabled=false}。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CrawlBudgetReconcileScheduler {

    private final JobFeignClient jobFeignClient;

    @Value("${app.job.budget-reconcile.enabled:true}")
    private boolean enabled;

    /**
     * 每天 04:10 跑一次（在 03:30 的岗位下架扫描、03:00 附近的任务收尾之后）。
     * 选凌晨：白天采集产生的预占单都已结算或被清扫，对账看到的是"昨天的最终状态"。
     */
    @Scheduled(cron = "${app.job.budget-reconcile.cron:0 10 4 * * ?}")
    public void reconcile() {
        if (!enabled) {
            log.info("采集额度对账已关闭（app.job.budget-reconcile.enabled=false），跳过");
            return;
        }
        try {
            // 按 Asia/Shanghai 算"今天"，与额度归属日、与 job-service 默认口径一致。
            String date = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString();
            Result<List<Map<String, Object>>> result = jobFeignClient.reconcileCrawlBudget(date);
            if (result == null || result.getCode() == null || result.getCode() != 200) {
                log.warn("采集额度对账调用失败：{}", result == null ? "空响应" : result.getMessage());
                return;
            }
            List<Map<String, Object>> mismatches = result.getData();
            if (mismatches == null || mismatches.isEmpty()) {
                log.info("采集额度对账完成：date={}，账本一致，无漂移", date);
            } else {
                // 差集本身由 job-service 逐条打 WARN；这里再汇总一次数量，便于巡检。
                log.warn("采集额度对账发现 {} 处漂移（date={}），详见 job-service 日志", mismatches.size(), date);
            }
        } catch (Exception e) {
            // 定时任务不能把异常抛出去：否则调度线程会记 ERROR，且可能波及其它定时任务。
            log.warn("采集额度对账调用异常（不影响其它定时任务）：{}", e.getMessage());
        }
    }
}
