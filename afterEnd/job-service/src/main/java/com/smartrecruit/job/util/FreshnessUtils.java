package com.smartrecruit.job.util;

import java.time.LocalDateTime;

/**
 * T23 / P0「数据新鲜度」的唯一口径来源。
 *
 * <p><b>T43 口径纠正：本类的"多旧"一律以采集时间 {@code createdAt} 为准，
 * 不再看 {@code updatedAt}。</b>
 *
 * <p>系统里有三个时间，语义完全不同，混用就会出错：
 * <ul>
 *   <li>{@code publishedAt} —— <b>平台发布时间</b>（BOSS 上挂出来的时间）。
 *       求职端卡片上那句"今天发布"说的是它，这是对的，本类不碰它。</li>
 *   <li><b>{@code createdAt} —— 我们首次采集到这条数据的时间。这是"数据有多旧"的唯一正确口径。</b></li>
 *   <li>{@code updatedAt} —— <b>这一行最后被写入的时间</b>，不是"我们最后一次采到它的时间"。</li>
 * </ul>
 *
 * <p><b>为什么不能用 {@code updatedAt}（这是答辩一定会被问的点，有实测事故）</b>：
 * <ol>
 *   <li>入库对重复职位是<b>「已存在则跳过」</b>（{@code JobIngestServiceImpl}），
 *       重采成功也不会回写这一行 —— 所以 {@code updatedAt} <b>永远不会因为"又采到了"而变新</b>；
 *       而 {@code createdAt} 是插入即采集时刻，语义正好是"我们什么时候拿到的"。</li>
 *   <li>{@code job.updated_at} 的列定义带 {@code ON UPDATE CURRENT_TIMESTAMP}，
 *       任何 ad-hoc UPDATE 都会把它刷成当天。S6 只回填了 industry / company_scale
 *       两个字段，就把 159 行的 updated_at 刷成当天，于是新鲜度面板从
 *       「fresh 56 / aging 221 / stale 43」变成「215 / 105 / <b>0</b>」——
 *       43 条陈旧数据凭空消失，面板宣称数据是今天采的。</li>
 *   <li>代码里也有主动写入：{@code JobServiceImpl#updateStatus} 只是切换上下线，
 *       却显式 {@code setUpdatedAt(now)}，同样会把数据标成"刚更新"。</li>
 * </ol>
 * 一句话：{@code updatedAt} 会被<b>非数据类写入</b>污染，{@code createdAt} 不会。
 * 本类因此改为只认 {@code createdAt}。
 *
 * <p>本类只做一件事：把"这条数据距采集过了几天"算出来并分档。
 * <b>它不判断数据对错，只回答"多旧"。</b>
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

    public static final String FRESH_LABEL = "3天内采集";
    public static final String AGING_LABEL = "4-7天";
    public static final String STALE_LABEL = "8-30天";
    public static final String VERY_STALE_LABEL = "30天以上";
    public static final String UNKNOWN_LABEL = "未知";

    // ======================= 计算 =======================

    /**
     * 距<b>采集时间</b>的整天数 —— T43 之后的正式口径，新代码一律用这个。
     *
     * <p>口径：{@code floor(now - collectedAt)}；{@code collectedAt} 为空返回
     * {@code null}（不猜、不填 0，也不退到别的列上 —— 见类注释里"缺字段就显示缺失"）。
     *
     * <p>为什么取"整天"而不是"精确到小时"：数据新鲜度是个档位概念，
     * 用户要的是"这条是不是一周前的"，不是"这条是 3 天 7 小时前的"。
     * 精确到小时只会制造虚假精度，还会让页面文案变得拗口。
     *
     * @param collectedAt 采集时间（{@code job.created_at}），可为 null
     * @param now         当前时刻，由调用方传入 —— 便于自检脚本固定"现在"做可重复断言
     * @return 整天数；无法计算时返回 null
     */
    public static Integer daysSinceCollected(LocalDateTime collectedAt, LocalDateTime now) {
        if (collectedAt == null || now == null) {
            return null;
        }
        long seconds = java.time.Duration.between(collectedAt, now).getSeconds();
        // 负数（数据时间在未来，时钟回拨或脏数据）按 0 天处理，不让"未来数据"变成负天数。
        return (int) Math.max(0, seconds / 86400L);
    }

    /**
     * 旧签名兼容入口：<b>{@code updatedAt} 已完全不参与计算</b>，只按采集时间 {@code createdAt} 算。
     *
     * <p>为什么还留着它而不是直接删：{@code T23SelfCheck} 要用它做<b>反证</b> ——
     * 同一个 {@code createdAt} 配上不同的 {@code updatedAt}（null / 今天 / 30 天前 / 未来）
     * 必须得到完全相同的天数和档位。一旦有人把口径改回 updatedAt，那条断言会立刻 FAIL。
     *
     * <p>@deprecated 新代码请用 {@link #daysSinceCollected}；保留本重载只为反证与兼容历史调用点。
     *
     * @param updatedAt 最近写入时间 —— <b>已被忽略</b>，留着只是为了让"它不影响结果"可被断言
     * @param createdAt 采集时间，可为 null
     * @param now       当前时刻
     * @return 整天数；无法计算时返回 null
     */
    public static Integer daysSince(LocalDateTime updatedAt, LocalDateTime createdAt, LocalDateTime now) {
        return daysSinceCollected(createdAt, now);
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
