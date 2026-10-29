package com.smartrecruit.job.budget.dto;

import lombok.Data;

/**
 * 预占请求（T147）。
 *
 * <p>页数由**调用方**换算好再传，服务端不再从"条数"推算：
 * 列表页与详情页的换算口径绑定平台（BOSS 15/页、智联 20/页、猎聘 40/页），
 * 而平台信息只有调用方知道。把换算留在一处（调用方），额度服务只管账。
 */
@Data
public class ReserveRequest {

    /** 本次要预占的列表页数（可为 0：回填任务没有列表页）。 */
    private int listPages;

    /** 本次要预占的详情页数（可为 0：不带 JD 的采集）。 */
    private int detailPages;

    /** backfill / crawl，仅用于记账与排障。 */
    private String purpose = "crawl";

    /** 业务任务标识（crawl_task id 或回填 taskId）。 */
    private String taskRef = "";

    /** 额度归属用户；null 视为 0（系统池）。 */
    private Long userId;
}
