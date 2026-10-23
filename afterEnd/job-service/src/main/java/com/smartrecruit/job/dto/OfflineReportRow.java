package com.smartrecruit.job.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 管理端「标注核实」队列的一行（T107）。
 *
 * <p><b>为什么不直接返回 {@code JobOfflineReport} 实体</b>：队列要显示岗位标题/公司/平台、
 * 标注人用户名、以及"这个岗位一共被多少人标过"—— 这些都不在标注明细表里。
 * 用 VO 一次 join 出来，比前端拿 id 再逐行查要少 N 次往返；
 * 也避免把 {@code job} 整行（含 {@code raw_text}，平均 2.6KB）拖进队列响应。
 */
@Data
public class OfflineReportRow {

    /** 标注记录 id（管理端操作的主键）。 */
    private Long id;

    private Long jobId;
    private String jobTitle;
    private String companyName;

    /** 岗位来源平台（boss / zhilian / liepin / user_submit），队列的"平台"筛选按它。 */
    private String source;

    /** 岗位当前状态：1 在招 / 0 已下架。确认下架后这里会变成 0。 */
    private Integer jobStatus;

    /** 岗位当前的下架原因（T102）；在招时为 null。 */
    private String jobOfflineReason;

    private Long userId;

    /** 标注人用户名；用户被删时为 null（不编造名字）。 */
    private String username;

    private String reason;

    /** 0 待核实 / 1 确认下架 / 2 驳回 / 3 重复忽略。 */
    private Integer status;

    private LocalDateTime createdAt;
    private LocalDateTime reviewedAt;
    private Long reviewedBy;
    private String reviewedByUsername;
    private String reviewNote;

    /**
     * 该岗位被标注的总次数（所有状态都算）。
     *
     * <p>队列默认按它倒序 —— 工单要求"优先看被多人标注的"：
     * 一条被 8 个人标过的岗位，和一条被 1 个人标过的，处理优先级显然不同。
     */
    private Integer reportedCount;

    /** 该岗位最早一条标注的时间（同次数时的第二排序键，也是"挂了多久"的度量）。 */
    private LocalDateTime firstReportedAt;

    /** 该岗位当前还有几条待核实（管理员确认下架时会一并置为"重复忽略"）。 */
    private Integer pendingCount;

    /** 标注人当前是否被封禁（前端显示"该用户已被限制标注"）。 */
    private Boolean userBanned;
}
