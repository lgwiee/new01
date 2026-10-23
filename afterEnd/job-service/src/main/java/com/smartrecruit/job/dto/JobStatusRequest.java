package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 岗位上下线请求体。
 * 前端调用 {@code PUT /api/job/{id}/status}，body 为 {@code {"status": 0或1, "reason": "…"}}。
 */
@Data
public class JobStatusRequest {

    /** 1=上线, 0=下线 */
    private Integer status;

    /**
     * 下架原因（T102，可选）。
     *
     * <p>只有 {@code status=0} 时才会被写入 {@code job.offline_reason}：
     * 不传就记 {@code manual}（管理员手动下架），传了就把原话记下来
     * （例如"公司确认停招"）。
     *
     * <p>上限 200 字符，与列宽一致；超长会被截断而不是报错 ——
     * 这条备注的价值在于"有人看得懂"，为了长度报 400 反而让人不想写。
     */
    private String reason;
}
