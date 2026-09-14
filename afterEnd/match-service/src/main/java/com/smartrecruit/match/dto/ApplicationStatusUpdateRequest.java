package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * 状态切换请求（P3 的"状态迁移校验"就是在这条路径上生效的）。
 *
 * <p>{@code status} 必填，可以是英文码（{@code INTERVIEWING}）或中文标签（{@code 面试中}），
 * 由 {@code ApplicationStatus.of} 解析；解析不出来直接 400，不做兜底。
 *
 * <p>{@code note} 可选：切状态时顺手补一句备注（例如"3 月 5 日二面"）。
 */
@Data
public class ApplicationStatusUpdateRequest {

    private String status;

    private String note;
}
