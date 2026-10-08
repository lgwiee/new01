package com.smartrecruit.match.task;

import com.smartrecruit.match.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 站内通知的定时扫描（T67 §C，生成入口之一）。
 *
 * <p><b>用的是 Spring 自带的 {@code @Scheduled}，没有引入任何新依赖或中间件</b>
 * （工单 §D.3：不引新依赖）。启用它只需要在启动类上加一个 {@code @EnableScheduling}。
 *
 * <p><b>为什么还要"启动后先跑一次"</b>：本项目是本地联调/答辩环境，服务是**手动启停**的。
 * 如果只写一个"每天 08:00"的 cron，那么在一次演示里它可能一次都不会触发，
 * 于是"通知是系统主动生成的"这件事根本无法被观察到。
 * 所以这里用 {@code initialDelay + fixedDelay}：
 * <ul>
 *   <li>{@code initialDelay = 30s} —— 启动后 30 秒跑第一轮，
 *       既不会和启动阶段抢资源，又能让"生成"在演示开始前就已经发生；</li>
 *   <li>{@code fixedDelay = 6h} —— 之后每 6 小时一轮，日常运行的节奏。</li>
 * </ul>
 *
 * <p><b>重复跑无害</b>：生成走的是带唯一键的幂等插入（见 {@code NotificationMapper#insertIfAbsent}），
 * 跑一百轮也只会有一条提醒。这正是"敢把间隔设得比较短"的前提。
 *
 * <p>整个方法包了 try-catch：定时任务里抛出的异常在 Spring 只体现为一条日志，
 * 不 catch 也不会有人注意到 —— 与其静默，不如每次都明确打一行"扫了多少、新增多少"。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationScanTask {

    /** 启动后多久跑第一轮（毫秒）。理由见类注释。 */
    private static final long INITIAL_DELAY_MS = 30_000L;

    /** 之后的轮询间隔（毫秒）：6 小时。 */
    private static final long FIXED_DELAY_MS = 6L * 60 * 60 * 1000;

    private final NotificationService notificationService;

    @Scheduled(initialDelay = INITIAL_DELAY_MS, fixedDelay = FIXED_DELAY_MS)
    public void scanStaleApplications() {
        long start = System.currentTimeMillis();
        try {
            int created = notificationService.generateForAllUsers();
            // 注意：新增 0 条不是错误 —— 说明"该提醒的都已经提醒过了"，
            // 这恰恰是幂等生效的正常表现，所以用 info 而不是 warn。
            log.info("站内通知扫描完成：本轮新增 {} 条，耗时 {} ms",
                    created, System.currentTimeMillis() - start);
        } catch (Exception e) {
            // 兜底：generateForAllUsers 内部已按用户隔离异常，走到这里说明是更外层的故障
            // （例如查不到"有投递的用户列表"）。打全栈，下一轮再试。
            log.error("站内通知扫描失败（不影响服务运行，下一轮重试）", e);
        }
    }
}
