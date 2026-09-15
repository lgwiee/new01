package com.smartrecruit.job.util;

import java.time.LocalDateTime;

/**
 * T23 / P0「数据新鲜度」的唯一口径来源。
 *
 * <p><b>先说清这一版想纠正什么：</b>T23 之前系统里有三个时间，但对外只暴露了一个，
 * 而且用错了：
 * <ul>
 *   <li>{@code publishedAt} —— <b>平台发布时间</b>（BOSS 上挂出来的时间）。
 *       求职端卡片上那句"今天发布"说的是它，这是对的。</li>
 *   <li>{@code createdAt} —— <b>我们首次采集</b>的时间。管理端 JobManage 原来把它
 *       当成"采集时间"显示，勉强算对，但和"最近更新"混为一谈了。</li>
 *   <li>{@code updatedAt} —— <b>我们最后一次写入/刷新</b>的时间。列一直在
 *       （{@code Job.java}），但没有任何接口或页面用过它 —— 也就是说
 *       "这条数据有多旧"这件事，用户完全看不到。</li>
 * </ul>
 *
 * <p>所以本类只做一件事：把"这条数据距上次更新过了几天"算出来并分档，
 * 让三个时间各归各位。<b>它不判断数据对错，只回答"多旧"。</b>
 *
 * <p>为什么单独建常量类而不是写在 Service 里：需求书要求"常量集中，不许散落魔法值"，
 * 且与 T16 的 {@code MatchScoreConstants}、T19 的 {@code CredibilityConstants} 保持一致
 * —— 答辩被问"为什么 3 天算新鲜"时能直接指到这个文件。
 */
public final class FreshnessUtils {

    private FreshnessUtils() {
    }

    // ======================= 档位边界（整天数） =======================

    /** ≤3 天：新鲜 */
    public static final int FRESH_MAX_DAYS = 3;

    /** 4–7 天：渐旧 */
    public static final int AGING_MAX_DAYS = 7;

    /** 8–30 天：陈旧 */
    public static final int STALE_MAX_DAYS = 30;

    /** >30 天：非常陈旧 */
    // 没有上界常量 —— 上界是无穷大，写个数字反而会误导。

    /**
     * 超过这个天数就进入"待刷新"候选（P1 的 stale 口径）。
     *
     * <p>取 7 而不是 30：30 天是"已经不能看了"，7 天是"该安排重采了"。
     * 刷新动作要有提前量，等到 STALE 再刷就已经晚了。
     */
    public static final int REFRESH_STALE_DAYS = 7;

    // ======================= 档位值 =======================

    public static final String FRESH = "FRESH";
    public static final String AGING = "AGING";
    public static final String STALE = "STALE";
    public static final String VERY_STALE = "VERY_STALE";

    /**
     * 两个时间都取不到时的档位。
     *
     * <p>需求书铁律 6："缺字段就显示'缺失'，不要默认值"。
     * 所以这里<b>不填 FRESH 也不填 0 天</b> —— 把"不知道"包装成"很新鲜"
     * 是最危险的一种默认值：它会让页面上所有陈旧数据看起来都很好。
     */
    public static final String UNKNOWN = "UNKNOWN";

    public static final String FRESH_LABEL = "3天内更新";
    public static final String AGING_LABEL = "4-7天";
    public static final String STALE_LABEL = "8-30天";
    public static final String VERY_STALE_LABEL = "30天以上";
    public static final String UNKNOWN_LABEL = "未知";

    // ======================= 计算 =======================

    /**
     * 距今整天数。
     *
     * <p>口径：{@code floor(now - updatedAt)}；{@code updatedAt} 为空时退到
     * {@code createdAt}；两者都为空返回 {@code null}（不猜、不填 0）。
     *
     * <p>为什么取"整天"而不是"精确到小时"：数据新鲜度是个档位概念，
     * 用户要的是"这条是不是一周前的"，不是"这条是 3 天 7 小时前的"。
     * 精确到小时只会制造虚假精度，还会让页面文案变得拗口。
     *
     * @param updatedAt 最近更新时间，可为 null
     * @param createdAt 首次采集时间，可为 null（仅在 updatedAt 为空时兜底）
     * @param now       当前时刻，由调用方传入 —— 便于自检脚本固定"现在"做可重复断言
     * @return 整天数；无法计算时返回 null
     */
    public static Integer daysSince(LocalDateTime updatedAt, LocalDateTime createdAt, LocalDateTime now) {
        LocalDateTime base = updatedAt != null ? updatedAt : createdAt;
        if (base == null || now == null) {
            return null;
        }
        long seconds = java.time.Duration.between(base, now).getSeconds();
        // 负数（数据时间在未来，时钟回拨或脏数据）按 0 天处理，不让"未来数据"变成负天数。
        return (int) Math.max(0, seconds / 86400L);
    }

    /** 按整天数分档。{@code days} 为 null 时返回 {@link #UNKNOWN}。 */
    public static String levelOf(Integer days) {
        if (days == null) {
            return UNKNOWN;
        }
        if (days <= FRESH_MAX_DAYS) {
            return FRESH;
        }
        if (days <= AGING_MAX_DAYS) {
            return AGING;
        }
        if (days <= STALE_MAX_DAYS) {
            return STALE;
        }
        return VERY_STALE;
    }

    /** 档位中文文案。 */
    public static String labelOf(String level) {
        if (level == null) {
            return UNKNOWN_LABEL;
        }
        switch (level) {
            case FRESH:
                return FRESH_LABEL;
            case AGING:
                return AGING_LABEL;
            case STALE:
                return STALE_LABEL;
            case VERY_STALE:
                return VERY_STALE_LABEL;
            default:
                return UNKNOWN_LABEL;
        }
    }

    /** 是否达到"该安排重新采集"的程度（P1 的 stale 判据）。 */
    public static boolean needsRefresh(Integer days) {
        return days != null && days > REFRESH_STALE_DAYS;
    }
}
