package com.smartrecruit.admin.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 采集「读超时 + 详情分批」的唯一策略来源（T115）。
 *
 * <h3>为什么单开一个类，而不是散在 CollectorClient / CrawlTaskServiceImpl 里各存一份</h3>
 * 同几个数字被<b>两个</b>地方读：
 * <ul>
 *   <li>{@link com.smartrecruit.admin.client.CollectorClient} —— 用它决定每次 HTTP 的读超时；</li>
 *   <li>{@link com.smartrecruit.admin.service.impl.CrawlTaskServiceImpl} —— 用它决定每批几条、批内每条详情之间等多久。</li>
 * </ul>
 * 两处各写一套的后果是"超时按 15 条算、分批按 5 条算"这种不配套的错误，
 * 而且只有真跑到线上才发现。收敛到一个类之后，{@link #readTimeoutSeconds} 是纯函数，
 * 可以在单测里直接把边界值钉死（见 {@code CrawlTimingPropertiesTest}）。
 *
 * <h3>T115 要解决的问题</h3>
 * 2026-10-26 实测 {@code crawl_task} id=73（BOSS / 广州 / Java / target 15 / with_detail=1）：
 * <pre>
 * status=2  fetched=0  inserted=0
 * error_message: I/O error on GET "http://127.0.0.1:8000/api/jobs/search": Read timed out
 * </pre>
 * 算账：采集端详情间隔已按社区经验从 4–6s 调到 <b>15–25s</b>（风控红线，不许动），
 * 15 条 × 15–25s ≈ 225–375s，而读超时写死 180s —— <b>只要勾了「同时抓取职位描述」，BOSS 任务必然超时</b>。
 * 10-23 能成功只是因为当时间隔还是 4–6s（15 条约 90s）。
 *
 * <p>所以超时不能再是一个常数，必须<b>由"这次最多几条"反推</b>：
 * {@code 60 + count × (delayMax + 5)}，上限 900s。
 * 其中 +5 是每条详情除间隔之外的自身耗时余量，60 是列表请求 + 序列化 + 收尾的固定开销。
 */
@Component
public class CrawlTimingProperties {

    /** 不带详情时的读超时（保持 T101 以来的 180s，行为不变）。 */
    private static final int DEFAULT_BASE_TIMEOUT_SECONDS = 180;

    /** 采集端 {@code detail_delay_min} 的默认值（api_server.py:452）。 */
    private static final int DEFAULT_DETAIL_DELAY_MIN_SECONDS = 15;

    /** 采集端 {@code detail_delay_max} 的默认值（api_server.py:453）—— 也是超时公式里的 delayMax。 */
    private static final int DEFAULT_DETAIL_DELAY_MAX_SECONDS = 25;

    /**
     * 每批几条。
     *
     * <p>5 不是拍脑袋：单批最坏 {@code 5 × 25 + 60 ≈ 185s}，
     * 既能被一次调用的读超时稳稳覆盖，又能在失败时只损失 5 条而不是整页 15 条。
     */
    private static final int DEFAULT_DETAIL_BATCH_SIZE = 5;

    /** 读超时硬上限。再大就等于没有超时，线程会被一条坏请求挂在那儿。 */
    private static final int MAX_TIMEOUT_SECONDS = 900;

    /** 每条详情除间隔之外的自身耗时余量（秒）。 */
    private static final int PER_ITEM_SLACK_SECONDS = 5;

    /** 一次采集调用的固定开销余量（秒）：建连、列表请求、响应解析、收尾。 */
    private static final int CALL_OVERHEAD_SECONDS = 60;

    private final int baseTimeoutSeconds;
    private final int detailDelayMinSeconds;
    private final int detailDelayMaxSeconds;
    private final int detailBatchSize;

    public CrawlTimingProperties(
            @Value("${collector.timeout-seconds:180}") int baseTimeoutSeconds,
            @Value("${collector.detail-delay-min-seconds:15}") int detailDelayMinSeconds,
            @Value("${collector.detail-delay-max-seconds:25}") int detailDelayMaxSeconds,
            @Value("${collector.detail-batch-size:5}") int detailBatchSize) {
        this.baseTimeoutSeconds = positiveOr(baseTimeoutSeconds, DEFAULT_BASE_TIMEOUT_SECONDS);
        this.detailDelayMinSeconds = positiveOr(detailDelayMinSeconds, DEFAULT_DETAIL_DELAY_MIN_SECONDS);
        this.detailDelayMaxSeconds = positiveOr(detailDelayMaxSeconds, DEFAULT_DETAIL_DELAY_MAX_SECONDS);
        this.detailBatchSize = positiveOr(detailBatchSize, DEFAULT_DETAIL_BATCH_SIZE);
    }

    /**
     * 本次调用的读超时（秒）。
     *
     * <p>不带详情：原样返回 {@code collector.timeout-seconds}（默认 180），<b>与改造前完全一致</b> ——
     * 工单验收第 3 条要求"不带详情时行为不变"，所以这条分支刻意不做任何放大。
     *
     * <p>带详情：{@code 60 + count × (delayMax + 5)}，封顶 900。
     * <ul>
     *   <li>count=5  → 60 + 5×30 = 210s</li>
     *   <li>count=15 → 60 + 15×30 = 510s（改造前是 180s，正是 id=73 被打死的原因）</li>
     *   <li>count=30 → 960 → 封顶 900s</li>
     * </ul>
     *
     * @param count      本次最多要几条（&lt;=0 按 1 算，避免算出比固定开销还小的超时）
     * @param withDetail 是否逐条补详情
     */
    public int readTimeoutSeconds(int count, boolean withDetail) {
        if (!withDetail) {
            return baseTimeoutSeconds;
        }
        int safeCount = Math.max(1, count);
        long computed = (long) CALL_OVERHEAD_SECONDS
                + (long) safeCount * (detailDelayMaxSeconds + PER_ITEM_SLACK_SECONDS);
        return (int) Math.min(computed, MAX_TIMEOUT_SECONDS);
    }

    /** 每批几条（默认 5）。 */
    public int getDetailBatchSize() {
        return detailBatchSize;
    }

    /** 批内两条详情之间的等待下限（秒，默认 15）。 */
    public int getDetailDelayMinSeconds() {
        return detailDelayMinSeconds;
    }

    /** 批内两条详情之间的等待上限（秒，默认 25）。 */
    public int getDetailDelayMaxSeconds() {
        return detailDelayMaxSeconds;
    }

    public int getBaseTimeoutSeconds() {
        return baseTimeoutSeconds;
    }

    private static int positiveOr(int value, int fallback) {
        return value > 0 ? value : fallback;
    }
}
