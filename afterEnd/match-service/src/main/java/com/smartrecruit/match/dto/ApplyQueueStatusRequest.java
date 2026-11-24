package com.smartrecruit.match.dto;

import lombok.Data;

/** PATCH /api/apply/queue/{id} 的请求体：用户点「通过」或「跳过」。 */
@Data
public class ApplyQueueStatusRequest {

    /** 只允许 APPROVED / REJECTED。 */
    private String status;
}
