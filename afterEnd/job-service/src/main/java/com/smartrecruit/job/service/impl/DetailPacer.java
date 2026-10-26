package com.smartrecruit.job.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.ThreadLocalRandom;

/**
 * 两次<b>详情</b>请求之间的强制间隔（T113）。
 *
 * <h3>为什么单独抽成一个 Bean，而不是在服务里写个 {@code Thread.sleep}</h3>
 * 两个原因，都不是"为了好看"：
 * <ol>
 *   <li><b>它是本单唯一的硬风控约束，必须能被单独测。</b> 服务里写死 sleep 时，
 *       单元测试要么真睡 15 秒（构建变慢，没人愿意跑），要么把整段逻辑 mock 掉
 *       （那就连"到底有没有间隔"都没测到）。抽出来之后，测试可以对它做
 *       {@code verify(pacer, times(n-1)).pause(...)} —— <b>"3 条目标恰好间隔 2 次"
 *       是个可断言的数字</b>，而不是注释里的一句话。</li>
 *   <li><b>它是一个跨进程的约定。</b> 采集端 {@code with_detail} 内部也是 15~25s
 *       （api_server.py 的 {@code detail_delay_min/max} 默认值），本类与之同区间 ——
 *       改的时候必须两边一起想，所以它值得有一个自己的位置和注释。</li>
 * </ol>
 *
 * <h3>为什么是 15~25 秒，不是更快</h3>
 * 2026-10-24 实测：详情请求 4~6s 间隔下第 15 条就吃软限流；社区经验 15~30s。
 * 撞上 code 35/36/32 的代价不是"慢一点"，是<b>账号停摆 30 分钟以上</b>，
 * 期间连正常采集都做不了 —— 这个代价由全体用户承担，所以下限不能松。
 *
 * <h3>为什么取随机而不是固定 15s</h3>
 * 固定间隔本身就是最容易被识别的机器特征。与采集端用同一个区间、同样随机，
 * 两层行为一致，也更好解释。
 */
@Slf4j
@Component
public class DetailPacer {

    /** 间隔下限（秒）。<b>不得低于 15</b> —— 见类注释。 */
    public static final int MIN_SEC = 15;

    /** 间隔上限（秒）。 */
    public static final int MAX_SEC = 25;

    /**
     * 睡 15~25 秒。
     *
     * @param reason 写进日志的"为谁等"，例如 {@code detail:job=34}。
     *               排障时能直接看出间隔是花在哪两条之间，而不是一堆孤立的"等待 18s"。
     */
    public void pause(String reason) {
        int seconds = ThreadLocalRandom.current().nextInt(MIN_SEC, MAX_SEC + 1);
        log.info("[T113] 详情限流：{} 前等待 {}s", reason, seconds);
        try {
            Thread.sleep(seconds * 1000L);
        } catch (InterruptedException e) {
            // 恢复中断标记再抛：被中断时已写进库的 JD 是有效的，不需要回滚；
            // 但必须让上层知道"没跑完"，否则会误报成功。
            Thread.currentThread().interrupt();
            throw new IllegalStateException("回填被中断（已处理的部分已落库，可重复调用，不会覆盖已有 JD）");
        }
    }
}
