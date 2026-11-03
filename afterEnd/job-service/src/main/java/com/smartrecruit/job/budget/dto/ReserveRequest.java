package com.smartrecruit.job.budget.dto;

import lombok.Data;

/**
 * 预占请求（T147；T168 起带平台）。
 *
 * <p>页数由**调用方**换算好再传，服务端不再从"条数"推算：
 * 列表页与详情页的换算口径绑定平台（BOSS 15/页、智联 20/页、猎聘 40/页），
 * 而平台信息只有调用方知道。把换算留在一处（调用方），额度服务只管账。
 */
@Data
public class ReserveRequest {

    /**
     * 平台（T168）：{@code boss} / {@code liepin} / {@code zhilian}（写成 {@code zhipin} 也认，会被归一）。
     *
     * <p><b>这个字段决定这笔额度记到哪本账上，所以不能省</b>：
     * 三个平台的上限不同（BOSS 60/150 是风控红线，猎聘 120/300，智联 120/150），
     * 而且必须互不占用。缺省（null/空白）按 {@code Platforms.DEFAULT}（boss）处理 ——
     * 那是改造前的唯一口径，兜底到它不会凭空放宽任何人的额度。
     */
    private String platform;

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
