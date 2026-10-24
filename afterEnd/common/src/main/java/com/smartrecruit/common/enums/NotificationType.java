package com.smartrecruit.common.enums;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 站内通知的类型字典（T67 §C）。
 *
 * <p>为什么要单独建一个枚举，而不是在生成通知的代码里写字符串字面量：
 * 通知表上有一条 <b>唯一索引 (user_id, type, biz_type, biz_id)</b> 在兜幂等 ——
 * 一旦某处把 {@code "APPLICATION_STALE"} 手打成 {@code "APPLICATION_STALED"}，
 * 幂等键就换了一把，同一件事会开始重复堆提醒，而这种错误**不会报错**，只会悄悄多出重复行。
 * 所以类型码只在这里定义一次，其它地方一律引用 {@link #getCode()}。
 *
 * <p>{@link #getBizType()} 是"这条通知说的是哪个业务域"：同一个人将来可能同时收到
 * 投递提醒、简历提醒、岗位提醒，幂等键里带上它，不同业务域之间才不会互相挤掉。
 */
public enum NotificationType {

    /**
     * 投递超期未更新：非终态且超过 14 天没有任何状态变更。
     *
     * <p>判据与"投递流水线体检"第 3 段完全一致（共用同一个阈值常量与同一套终态判定），
     * 保证"体检里看到的"和"通知里提醒的"永远是同一批数据。
     */
    APPLICATION_STALE("投递超期无进展", "APPLICATION", "投递流水线"),

    // ==================== T78 ④：用户投稿岗位（收件人 = 投稿人） ====================
    // 三条同属 biz_type=JOB_SUBMIT、biz_id=job.id 的"同一件事"，
    // 靠 type 区分"提交 / 通过 / 驳回"三个阶段 —— 唯一键是
    // (user_id, type, biz_type, biz_id)，type 不同即三行并存，正合"三个阶段各留一条"。

    /**
     * 投稿已受理（**T78 起这一行同时承担"谁投了哪个岗位"的关联存储**）。
     *
     * <p><b>为什么需要一个"已提交"通知</b>：{@code job} 表<b>没有投稿人列</b>
     * （T78 工单 §D 禁止改表），审核通过时要通知投稿人就无从得知收件人。
     * 本行把 {@code user_id} 写成"投稿人"，{@code biz_id} 写成 {@code job.id} ——
     * 审核时按 (biz_type=JOB_SUBMIT, biz_id=jobId) 反查出收件人。
     * 这是**用 user_id 的本来语义**（收件人）承载关联，不是语义借用；
     * 但它使这一行成为功能依赖 ⇒ 投稿入库与它同事务（见 JobSubmitServiceImpl）。
     */
    JOB_SUBMIT_RECEIVED("岗位投稿已提交", "JOB_SUBMIT", "岗位投稿"),

    /** 投稿审核通过（岗位已上线）。与 JOB_SUBMIT_RECEIVED 同一人、同一 jobId。 */
    JOB_SUBMIT_APPROVED("岗位投稿已通过", "JOB_SUBMIT", "岗位投稿"),

    /** 投稿未通过（管理员驳回 / 审核后下架）。 */
    JOB_SUBMIT_REJECTED("岗位投稿未通过", "JOB_SUBMIT", "岗位投稿"),

    // ==================== T107：岗位标注的恶意治理（收件人 = 标注人） ====================
    // 两条同属 biz_type=JOB_REPORT，biz_id = 被判定恶意的那条 job_offline_report.id。
    // 用 report.id 而不是 job_id 做 biz_id 是刻意的：
    //   ① 唯一键 (user_id, type, biz_type, biz_id) 要保证"每次恶意驳回各自留一条"，
    //      用 job_id 的话同一岗位第二次被判恶意时会被幂等键挡掉，用户根本收不到第二次提醒；
    //   ② 它确实是这条通知指向的业务主键（哪一条标注被判了），不是语义借用。

    /**
     * 连续 3 天标注被判定为恶意：发提醒 + 当日禁止再标注。
     *
     * <p>工单指定文案（本行实现逐字照抄，见 {@code JobOfflineReportServiceImpl}）：
     * 「你最近 3 天的岗位标注被管理员判定为无效（原因：xxx）。恶意标注会影响其他求职者的判断，
     * 请如实标注；再次发生将限制该功能。」
     */
    JOB_REPORT_MALICIOUS("岗位标注被判无效", "JOB_REPORT", "岗位标注"),

    /** 第 4 次恶意：标注功能被永久限制（{@code banned_until = 9999-12-31}）。 */
    JOB_REPORT_BANNED("岗位标注功能已被限制", "JOB_REPORT", "岗位标注"),

    // ==================== T78 ②：问题反馈（收件人 = 管理员） ====================
    /**
     * 收到用户反馈。
     *
     * <p><b>方向与其它类型相反</b>：其它通知是"系统 → 用户"，这一条是"用户 → 管理员"
     * （收件人是 {@code role=1} 的账号）。因此 {@code user_id} 存的是<b>管理员 id</b>，
     * 而 {@code content} 里带的是"谁提的、提了什么"。
     *
     * <p>{@code biz_id} 用**提交毫秒时间戳**（工单 §0-1 拍板）：
     * 反馈本身没有业务主键（不落新表），而唯一键
     * (user_id, type, biz_type, biz_id) 要求一个"去重值"。
     * ⚠️ <b>语义借用（答辩必须能解释）</b>：这里的 biz_id <b>不是</b>业务主键，
     * 而是一个单调递增的去重戳 —— 它唯一保证的是"同一个管理员不会因同一次提交收到两行"。
     */
    FEEDBACK_SUBMITTED("用户反馈", "FEEDBACK", "问题反馈");

    private final String code;
    private final String label;
    private final String bizType;
    private final String bizTypeLabel;

    NotificationType(String label, String bizType, String bizTypeLabel) {
        this.code = name();
        this.label = label;
        this.bizType = bizType;
        this.bizTypeLabel = bizTypeLabel;
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    /** 业务域码（幂等键的第三段）。 */
    public String getBizType() {
        return bizType;
    }

    public String getBizTypeLabel() {
        return bizTypeLabel;
    }

    /** 忽略大小写解析；认不出来返回 null。 */
    public static NotificationType of(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        for (NotificationType type : values()) {
            if (type.code.equalsIgnoreCase(trimmed) || type.label.equals(trimmed)) {
                return type;
            }
        }
        return null;
    }

    public static List<String> codes() {
        return java.util.Arrays.stream(values()).map(NotificationType::getCode).collect(Collectors.toList());
    }

    public static List<Map<String, Object>> options() {
        return java.util.Arrays.stream(values()).map(type -> {
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("code", type.code);
            option.put("label", type.label);
            option.put("bizType", type.bizType);
            option.put("bizTypeLabel", type.bizTypeLabel);
            return option;
        }).collect(Collectors.toList());
    }

    @Override
    public String toString() {
        return code;
    }
}
