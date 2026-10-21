package com.smartrecruit.job.task;

import com.smartrecruit.job.service.JobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

/**
 * T93 任务2：job-service 启动完成后<b>异步</b>预热统计与筛选项缓存。
 *
 * <p><b>为什么要做</b>：{@code /api/job/credibility-stats} 冷路径实测 330ms（命中并缓存后 22ms），
 * {@code /api/job/filter-options} 也有类似冷开销。它们在 {@code JobCacheService} 里分别落到
 * {@code job:credibility-stats} / {@code job:filter-options} 两个 Redis 键，但 TTL 会过期，
 * 重启后第一次访问必然走冷路径。本监听器在应用就绪后后台线程里各调一次真实 service 方法，
 * 把这两个缓存提前填好（成本极低，只是一次 DB 扫描 + 一次写缓存），
 * 于是重启后人工第一次点开统计页直接命中缓存、&lt;100ms。
 *
 * <p><b>不阻塞启动 / 不拖慢 Nacos 注册</b>：同 match-service 的预热监听器，
 * 这里也只是 {@code new Thread().start()} 后立刻返回。
 *
 * <p><b>失败只 WARN</b>：预热异常被 catch 打 WARN 并结束，不影响服务可用。
 *
 * <p><b>为什么能直调 service 方法</b>：{@code credibilityStats()} / {@code filterOptions()} 都是
 * 纯 DB + 缓存的内部实现，不需要请求上下文、不需要 token，在后台线程里调用完全成立。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JobWarmupListener implements ApplicationListener<ApplicationReadyEvent> {

    private final JobService jobService;

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        log.info("JOB-WARMUP begin");
        new Thread(this::warmup, "job-warmup").start();
    }

    private void warmup() {
        try {
            // 真实调用路径：这两个方法内部会写 job:credibility-stats / job:filter-options 缓存。
            jobService.credibilityStats();
            jobService.filterOptions();
            log.info("JOB-WARMUP done (credibility-stats + filter-options cached)");
        } catch (Exception e) {
            log.warn("JOB-WARMUP 预热失败（不影响服务可用）：{}", e.getMessage(), e);
        }
    }
}
