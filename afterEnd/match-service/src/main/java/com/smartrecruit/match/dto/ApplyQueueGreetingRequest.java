package com.smartrecruit.match.dto;

import lombok.Data;

/** PATCH /api/apply/queue/{id}/greeting 的请求体：用户在行内改写招呼语。 */
@Data
public class ApplyQueueGreetingRequest {

    /** 非空，且不超过 120 个字符（按 Unicode code point 计）。 */
    private String greeting;
}
