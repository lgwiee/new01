package com.smartrecruit.admin.task;

import com.smartrecruit.admin.service.CollectorOpsService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * T95 任务3：采集端看门狗（轻量自愈）。
 *
 * <p><b>背景</b>：8000 采集端是会话级子进程，跑一阵就消失，页面上的任务直接
 * {@code Connection refused}。今天靠手动 {@code POST /api/admin/collector/start} 拉起来，不可持续。
 *
 * <p><b>行为</b>：
 * <ol>
 *   <li>每 60s 探测 {@code http://127.0.0.1:8000/health}（复用 {@link CollectorOpsService#health()}，
 *       2s 连接超时，秒级失败）；</li>
 *   <li>DOWN 且<b>最近 10 分钟内没有人工停止标记</b>时，调用现有的 {@link CollectorOpsService#start()} 拉起；</li>
 *   <li>每 60s <b>最多尝试 1 次</b>重启；连续失败 5 次后降级为每 10 分钟一次，避免疯狂重启；</li>
 *   <li>每次拉起动作写 INFO 日志（含次数）；状态通过 {@code /api/admin/collector/health} 响应里的
 *       {@code watchdog} 字段暴露（只加字段，不改原结构）。</li>
 * </ol>
 *
 * <p><b>开关</b>：{@code collector.watchdog.enabled}（默认 true）。演示时设为 false 即可关掉自愈，
 * 避免自动拉起干扰现场。
 *
 * <p><b>注意</b>：{@code start()} 内部会阻塞轮询最多 60s 等采集端上线，这段时间本看门狗线程被占用；
 * admin-service 当前没有别的 {@code @Scheduled} 任务，单线程调度器够用。
 */
@Slf4j
@Component
public class CollectorWatchdog {

    private final CollectorOpsService collectorOpsService;

    @Value("${collector.watchdog.enabled:true}")
    private boolean enabled;

    private volatile long lastProbeAtMs = 0;
    private volatile long lastStartAtMs = 0;
    private final AtomicLong startCount = new AtomicLong(0);
    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private volatile boolean degraded = false;
    private volatile long lastDegradedRunAtMs = 0;

    public CollectorWatchdog(CollectorOpsService collectorOpsService) {
        this.collectorOpsService = collectorOpsService;
    }

    @Scheduled(fixedDelay = 60000)
    public void tick() {
        if (!enabled) {
            return;
        }
        long now = System.currentTimeMillis();
        // 降级模式：每 10 分钟才真正跑一次探测。
        if (degraded) {
            if (now - lastDegradedRunAtMs < Duration.ofMinutes(10).toMillis()) {
                return;
            }
            lastDegradedRunAtMs = now;
        }
        lastProbeAtMs = now;

        Map<String, Object> health = collectorOpsService.health();
        boolean up = Boolean.TRUE.equals(health.get("up"));
        if (up) {
            // 采集端健康：清零连败计数，退出降级。
            consecutiveFailures.set(0);
            degraded = false;
            return;
        }

        // DOWN：最近 10 分钟内有「人工停止」标记则不自动拉起（维护窗口）。
        if (collectorOpsService.isManualStopWithin(Duration.ofMinutes(10))) {
            log.info("WATCHDOG 采集端 DOWN，但 10 分钟内有「人工停止」标记，跳过自动拉起");
            return;
        }

        long n = startCount.incrementAndGet();
        log.info("WATCHDOG 采集端 DOWN，第 {} 次尝试自动拉起（collector.watchdog.enabled=true）", n);
        lastStartAtMs = System.currentTimeMillis();
        try {
            Map<String, Object> r = collectorOpsService.start();
            boolean nowUp = Boolean.TRUE.equals(r.get("up"));
            if (nowUp) {
                consecutiveFailures.set(0);
                degraded = false;
                log.info("WATCHDOG 第 {} 次拉起成功，采集端已恢复", n);
            } else {
                int f = consecutiveFailures.incrementAndGet();
                log.warn("WATCHDOG 第 {} 次拉起后采集端仍 DOWN（连续失败 {} 次）", n, f);
                maybeDegrade(f);
            }
        } catch (Exception e) {
            int f = consecutiveFailures.incrementAndGet();
            log.error("WATCHDOG 第 {} 次拉起异常（连续失败 {} 次）：{}", n, f, e.getMessage());
            maybeDegrade(f);
        }
    }

    private void maybeDegrade(int f) {
        if (f >= 5) {
            degraded = true;
            lastDegradedRunAtMs = System.currentTimeMillis();
            log.warn("WATCHDOG 连续失败 {} 次，降级为每 10 分钟探测一次", f);
        }
    }

    /** {@code /api/admin/collector/health} 响应里附加的看门狗状态（只加字段，不改原结构）。 */
    public Map<String, Object> status() {
        Map<String, Object> wd = new LinkedHashMap<>();
        wd.put("lastProbeAt", lastProbeAtMs == 0 ? null : Instant.ofEpochMilli(lastProbeAtMs).toString());
        wd.put("lastStartAt", lastStartAtMs == 0 ? null : Instant.ofEpochMilli(lastStartAtMs).toString());
        wd.put("startCount", startCount.get());
        return wd;
    }
}
