package com.smartrecruit.job.report;

import java.time.LocalDateTime;

/**
 * T107 岗位下架标注的取值与阈值（<b>唯一一份定义</b>）。
 *
 * <p>为什么把 10 / 3 / 4 / 9999-12-31 这些数字收在一个类里：它们不是"随手写的魔法数"，
 * 而是工单明确的产品规则 —— 分散在 service、SQL、前端文案里，改一次口径要改五处，
 * 而且漏掉的那一处不会报错，只会悄悄按旧口径跑。这里定义一次，别处一律引用。
 */
public final class OfflineReportConstants {

    private OfflineReportConstants() {
    }

    // ==================== 标注记录状态 ====================

    /** 待核实：进了队列，还没人处理。 */
    public static final int STATUS_PENDING = 0;
    /** 确认下架：管理员认了，岗位已走 T102 的下架链路。 */
    public static final int STATUS_CONFIRMED = 1;
    /** 驳回（未下架）：管理员认为岗位没问题。 */
    public static final int STATUS_REJECTED = 2;
    /** 重复忽略：同岗位已被别的记录确认/驳回，这条不再单独处理。 */
    public static final int STATUS_DUPLICATE = 3;

    // ==================== 限额与恶意治理 ====================

    /** 每用户每日最多标注条数。 */
    public static final int DAILY_LIMIT = 10;

    /** 连续恶意天数达到这个值 → 发站内提醒 + 当日禁止再标注。 */
    public static final int MALICIOUS_NOTIFY_DAYS = 3;

    /** 连续恶意天数达到这个值 → {@code banned_until} 置为永久。 */
    public static final int MALICIOUS_BAN_DAYS = 4;

    /**
     * "永久封禁"的截止时间。
     *
     * <p>用 {@code 9999-12-31 23:59:59} 而不是 {@code NULL}：{@code NULL} 的语义是
     * "从来没封过"，两者必须能区分开 —— 否则管理端看到一个 NULL 就没法判断
     * 这是"正常用户"还是"永久封禁被谁清空了"。
     */
    public static final LocalDateTime BANNED_FOREVER = LocalDateTime.of(9999, 12, 31, 23, 59, 59);

    // ==================== 文案码（前端据它出提示） ====================

    /** 超过每日限额。与 HTTP/业务码 429 一起返回。 */
    public static final String CODE_LIMIT_EXCEEDED = "REPORT_LIMIT_EXCEEDED";

    /** 已被限制标注（第 3 次恶意的当日封禁 / 第 4 次恶意的永久封禁）。 */
    public static final String CODE_BANNED = "REPORT_BANNED";

    /** 标注内容校验失败（原因过长、岗位已下架等）。 */
    public static final String CODE_REJECTED = "REPORT_REJECTED";

    // ==================== 与 T102 的衔接 ====================

    /**
     * 写进 {@code job.offline_reason} 的值。
     *
     * <p>它是"用户上报 → 管理员确认"这条路的专用原因，与 {@code manual} /
     * {@code detail_404} / {@code not_in_list_7d} 并列。保留独立取值是为了
     * 数据质量面板能回答"有多少岗位是被用户标注下架的" ——
     * 混进 {@code manual} 就再也拆不出来了。
     */
    public static final String OFFLINE_REASON_USER_REPORT = "user_report";

    /** 核实备注里的恶意标记（工单指定：{@code review_note} 标记 malicious）。 */
    public static final String REVIEW_NOTE_MALICIOUS = "malicious";

    /** 因重复被忽略时写进备注的值。 */
    public static final String REVIEW_NOTE_DUPLICATE = "duplicate";

    /** 用户填的原因最大长度，与列宽一致（超长截断而不是报错）。 */
    public static final int REASON_MAX_LENGTH = 100;

    /** 核实备注最大长度，与列宽一致。 */
    public static final int REVIEW_NOTE_MAX_LENGTH = 200;

    /** 用户可选的原因（后端只做长度校验，不做枚举校验 —— "其它"允许自由描述）。 */
    public static final String[] REASON_OPTIONS = {"page_unreachable", "filled", "cancelled", "other"};
}
