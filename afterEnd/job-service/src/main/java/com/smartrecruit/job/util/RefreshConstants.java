package com.smartrecruit.job.util;

import java.util.List;

/**
 * T23 / P1「重新采集」的常量。
 *
 * <p>单独建类的原因与 {@link FreshnessUtils} 一致：需求书要求常量集中。
 * 答辩被问"一次最多刷几条、为什么"时能直接指到这里。
 */
public final class RefreshConstants {

    private RefreshConstants() {
    }

    /** 行业为空（T17 之后采集的行才有值，存量 249 行里最大的一块缺口） */
    public static final String REASON_MISSING_INDUSTRY = "missing_industry";

    /** 公司规模为空 */
    public static final String REASON_MISSING_SCALE = "missing_scale";

    /**
     * 采集时间过久 —— 距<b>采集时间</b>（{@code created_at}）超过
     * {@link FreshnessUtils#REFRESH_STALE_DAYS} 天。
     *
     * <p>T43：判据从 updated_at 改成 created_at，与新鲜度口径统一
     * （updated_at 会被回填这类非数据写入刷新，用它挑"该重采的"会挑错）。
     */
    public static final String REASON_STALE = "stale";

    /** 对外接受的 reason 全集，顺序即文档顺序。 */
    public static final List<String> REASONS =
            List.of(REASON_MISSING_INDUSTRY, REASON_MISSING_SCALE, REASON_STALE);

    /**
     * 单次刷新的硬上限 20 条。
     *
     * <p>这个数字来自需求书 §3.2，不是随手定的：采集节奏受窗口时刻表约束
     * （12:00–13:00 四次 / 20:00–20:50 四次 / 00:00–00:30 三次，
     * 两次之间至少 12 分钟，日上限 11 轮 —— DSH 2026-09-16 落地在 drip-watchdog.ps1）。
     * 风控刚解封，单批条数必须卡死，否则"多刷一点覆盖率"这种想法
     * 会很容易把刚解封的账号再送进去。
     */
    public static final int MAX_BATCH = 20;

    /** 默认批次大小（调用方不传 limit 时用）。取上限的一半，留余量。 */
    public static final int DEFAULT_BATCH = 10;

    /** 计划里每条的动作值。目前只有 REFRESH 一种，留成常量是为了将来扩展不留魔法值。 */
    public static final String ACTION_REFRESH = "REFRESH";

    /** 计划头部的执行说明，前端/报告直接展示，避免"生成了计划但没人知道该怎么用"。 */
    public static final String PLAN_NOTE =
            "本接口只生成刷新计划，不执行任何采集。真正采集必须走既有链路："
                    + "drip-collect.ps1 → admin-service → 采集端（8000），"
                    + "并受窗口时刻表与日上限约束（12:00-13:00 四次 / 20:00-20:50 四次 / "
                    + "00:00-00:30 三次，两次间隔≥12 分钟，日上限 11 轮）。"
                    + "不许为了提升覆盖率临时提高频率。";
}
