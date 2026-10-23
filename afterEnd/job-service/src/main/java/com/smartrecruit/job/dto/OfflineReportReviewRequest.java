package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 管理员驳回一条标注的请求体（T107）：{@code POST /api/job/admin/offline-report/{id}/reject}。
 */
@Data
public class OfflineReportReviewRequest {

    /**
     * 是否判定为恶意（前端对应"勾选：判定为恶意"）。
     *
     * <p>默认 {@code false}：不勾就是普通驳回，不进恶意计数。
     * 这个默认值是刻意的 —— "没勾"不能被理解成"勾了但传了 null"，
     * 因为恶意会累积到封禁，误判的代价落在用户身上。
     */
    private Boolean malicious;

    /** 核实备注（可选）。勾了恶意时，备注会以 {@code malicious} 开头存进 {@code review_note}。 */
    private String note;
}
