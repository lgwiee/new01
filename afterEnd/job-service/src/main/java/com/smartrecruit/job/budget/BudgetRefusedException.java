package com.smartrecruit.job.budget;

/**
 * 额度拒绝（T147）。
 *
 * <h3>为什么带 {@code code} 字段，而不是只带一句 message</h3>
 * 拒绝有四种完全不同的原因，处理方式也不同：
 * <ul>
 *   <li>{@code DAILY_LIMIT} —— 今天真用完了，等到明天；</li>
 *   <li>{@code BROWSER_REPORT_INVALID} —— 上报的实际页数超过预占，<b>这是异常</b>，要查；</li>
 *   <li>{@code CROSS_DAY} —— 昨天的预占单今天来结算，属于把系统挂了一夜；</li>
 *   <li>{@code RESERVATION_NOT_FOUND} / {@code RESERVATION_CLOSED} —— 单号错或重复结算。</li>
 * </ul>
 * 只给一句中文，前端就只能"弹个红条"，运维也没法按类型统计。
 * 这里的 code 与 {@code CollectErrorCodes} 用同一套命名（见 T147 任务1），
 * 前端拿同一张字典表就能翻译。
 */
public class BudgetRefusedException extends RuntimeException {

    /** 今日额度不足。 */
    public static final String DAILY_LIMIT = "DAILY_LIMIT";

    /** 实际页数 > 预占页数（疑似绕过，或采集端上报口径变了）。 */
    public static final String BROWSER_REPORT_INVALID = "BROWSER_REPORT_INVALID";

    /** 预占单所属日与今天不一致，不可复用。 */
    public static final String CROSS_DAY = "CROSS_DAY";

    /** 预占单不存在。 */
    public static final String RESERVATION_NOT_FOUND = "RESERVATION_NOT_FOUND";

    private final String code;

    public BudgetRefusedException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
