package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 岗位上下线请求体。
 * 前端调用 PUT /api/job/{id}/status，body 为 {"status": 0或1}。
 */
@Data
public class JobStatusRequest {

    /** 1=上线, 0=下线 */
    private Integer status;
}
