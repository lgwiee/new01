package com.smartrecruit.match.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 投递列表/看板的一行：{@code application} 的字段 + 岗位摘要 + 前端要直接用的派生字段。
 *
 * <p>派生字段（{@code statusLabel} / {@code nextStates} / {@code terminal} / {@code daysSinceUpdate}）
 * <b>由服务层用常量类算好再下发</b>，前端不再自己维护一份"哪些状态能跳到哪些状态"的映射 ——
 * 状态机只有一处定义（{@code ApplicationStatus}），前端只负责按 {@code nextStates} 渲染按钮。
 */
@Data
public class ApplicationView {

    private Long id;

    private Long userId;

    private Long jobId;

    private Long matchId;

    private Long resumeId;

    private Long aiQueueId;

    private String aiQueueStatus;

    /** 状态码（7 个之一）。 */
    private String status;

    /** 状态中文标签。 */
    private String statusLabel;

    /** 状态码非法时为 true —— 健康检查会把这类行挑出来，页面也能把它们标红而不是崩掉。 */
    private boolean statusIllegal;

    /** 来源渠道码。 */
    private String source;

    private String sourceLabel;

    /** 当前状态是不是终态（前端据此禁用状态切换按钮）。 */
    private boolean terminal;

    /** 从当前状态还能合法迁到哪些状态（码），前端据此渲染可点的按钮。 */
    private List<String> nextStates = new ArrayList<>();

    private LocalDateTime appliedAt;

    private LocalDateTime statusChangedAt;

    /** 距上次状态变更多少天，用于展示"卡了多久"。 */
    private long daysSinceUpdate;

    private String note;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    // ---- 来自 job 表 ----

    private String jobTitle;

    private String companyName;

    private String city;

    private String salaryRange;

    private String jobSourceUrl;
}
