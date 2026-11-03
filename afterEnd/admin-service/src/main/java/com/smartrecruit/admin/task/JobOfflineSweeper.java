package com.smartrecruit.admin.task;

import com.smartrecruit.admin.client.JobFeignClient;
import com.smartrecruit.common.result.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 每日「太久没出现 → 自动下架」扫描（T102 / 任务2-3）。
 *
 * <h3>为什么调度放在 admin-service，逻辑放在 job-service</h3>
 * job-service 自己<b>没有</b> {@code @Scheduled}，而且这是个刻意的设计约束：
 * 它的 {@code /api/**} 全挂在登录过滤器后面，后台线程没有请求上下文、拿不到 token，
 * 一旦要在服务内部触发写操作，就得为"后台线程怎么自证身份"再设计一套东西
 * （{@code SecurityConfig} 的注释里把这条写成了规则）。
 *
 * <p>admin-service 本来就有 {@code @EnableScheduling} 和 {@code CollectorWatchdog} 的先例，
 * 所以调度放这里；真正的判定与写库仍然在 job-service 的
 * {@code JobService#offlineStaleJobs} 里 —— 表归它管，SQL 不该散到第二个服务。
 *
 * <h3>做了什么</h3>
 * 调 job-service 的 {@code POST /internal/job/offline-stale?days=7}，它会把
 * 「在招 + 超过 N 天没被看到」的岗位置为 {@code status=0, offline_reason=not_in_list_7d}。
 *
 * <h3>T162：本任务与手动入口共用同一道比例护栏</h3>
 * 候选占在招比例超过 {@code app.job.offline-sweep.max-ratio}（默认 0.3）时，
 * job-service 会<b>拒绝执行</b>并回 {@code code=409}，本任务只记一条 WARN、不改库。
 * 这里的 {@code force} 硬编码为 {@code false}，<b>不给定时任务留绕过闸门的口子</b> ——
 * 它无人值守，若能 force，护栏就只约束得住"人在场"的那条路，
 * 而 95.6% 这种形态恰恰会在凌晨三点无人看管时发生。
 * 真要越过，只能由管理员在管理端显式 {@code force=true}（见 {@code AdminJobOfflineSweepController}）。
 *
 * <h3>为什么默认 7 天</h3>
 * 采集是每天 5 轮，一个岗位连着 7 天一次都没出现在任何列表里，基本可以判定已经下架；
 * 再短会误伤"冷门岗位偶尔没翻到"，再长则用户会在列表里看到一堆失效岗位。
 *
 * <h3>怎么关掉</h3>
 * {@code app.job.offline-sweep.enabled=false}。演示时如果想避免"早上起来发现一堆被下架"，
 * 关掉它比改 cron 更直接（改了 cron 也会在演示结束后的某天突然跑起来）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JobOfflineSweeper {

    private final JobFeignClient jobFeignClient;

    @Value("${app.job.offline-sweep.enabled:true}")
    private boolean enabled;

    /**
     * 天数阈值。T163：兜底值 7 → 30，与 yaml 的 {@code app.job.offline-sweep.days} 和
     * 两个 Controller 的 {@code defaultValue} 保持同一套默认。
     *
     * <p>为什么要动这个"只是兜底"的值：yaml 缺失时定时任务会退回 7，而手动入口是 30 ——
     * 那正是 T163 要消掉的"同一天两个答案"。兜底值不是"不会用到"，它是"出事时才用到"，
     * 而出事的时候恰恰最不该给出另一个答案。
     *
     * <p>取 30 的理由（与 yaml 注释同一句）：实测一天只能刷 ~120 条僵尸岗
     * （每页 15 条只命中 1~3 条），清完 1500+ 条要 13 天，7 天阈值必然误伤在招岗位。
     */
    @Value("${app.job.offline-sweep.days:30}")
    private int days;

    /**
     * 每天 03:30 跑一次。选这个时间的原因：
     * 采集是白天跑的，凌晨扫描看到的是"昨天为止最后一次被看到"的完整状态；
     * 凌晨也几乎没人用列表，即使误判，也有一整个白天可以被人发现并恢复。
     */
    @Scheduled(cron = "${app.job.offline-sweep.cron:0 30 3 * * ?}")
    public void sweep() {
        if (!enabled) {
            log.info("岗位下架扫描已关闭（app.job.offline-sweep.enabled=false），跳过");
            return;
        }
        try {
            // T162：定时任务走的是**同一个**护栏。force 硬编码 false ——
            // 定时任务是最不该拥有"绕过安全闸"权限的调用方：它无人值守，
            // 一旦能 force，护栏就只对"人"有效，而真正的破坏恰恰发生在凌晨三点。
            Result<Map<String, Object>> result = jobFeignClient.offlineStale(days, false, "cron");
            if (result == null || result.getCode() == null) {
                log.warn("岗位下架扫描失败：空响应");
                return;
            }

            // 409 = 被比例护栏拦下。这不是失败，是护栏按设计工作了 ——
            // 用 WARN 记清楚"没动库"，且必须带上那组数字，否则第二天看到这条
            // 也不知道该不该人工介入。审计字段与 job-service 侧保持一致。
            if (result.getCode() == 409) {
                log.warn("岗位下架扫描被护栏拒绝（未改动任何行）：trigger=cron, days={}, 原因={}",
                        days, result.getMessage());
                return;
            }
            if (result.getCode() != 200) {
                log.warn("岗位下架扫描失败：{}", result.getMessage());
                return;
            }

            Map<String, Object> data = result.getData();
            Object offline = data == null ? null : data.get("offline");
            Object candidates = data == null ? null : data.get("candidates");
            Object ratio = data == null ? null : data.get("ratio");
            Object remaining = data == null ? null : data.get("remaining");
            if (offline != null && !"0".equals(String.valueOf(offline))) {
                // 下架数量非 0 时用 WARN：这是一个会改变用户可见内容的动作，值得被看见。
                log.warn("岗位下架扫描完成：trigger=cron, {} 天未出现，候选 {} 条，比例 {}，已下架 {} 条，剩余 {} 条",
                        days, candidates, ratio, offline, remaining);
            } else {
                log.info("岗位下架扫描完成：trigger=cron, {} 天未出现，无新增下架（候选 {} 条）", days, candidates);
            }
        } catch (Exception e) {
            // 定时任务不能把异常抛出去：Spring 的调度线程会记一条 ERROR，
            // 但这里补一句"下架扫描失败"能让排查时一眼定位到是哪个任务。
            log.warn("岗位下架扫描调用失败（不影响其它定时任务）：{}", e.getMessage());
        }
    }
}
