package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 投稿受理结果（T78 ④-1）。
 *
 * <p>刻意把"受理了但还没上线"这件事<b>显式回给前端</b>（{@code status=0} + {@code notice}），
 * 而不是只回一个 id：用户最需要知道的是"接下来会发生什么"。
 */
@Data
public class JobSubmitResponse {

    /** 新入库的岗位 id —— 审核（{@code PUT /api/job/{jobId}/status}）要用它。 */
    private Long jobId;

    /** 入库状态，恒为 0（待审）。语义与"已下线"重叠的取舍见报告。 */
    private Integer status;

    /** 来源标识，恒为 {@code user_submit}。 */
    private String source;

    /** 面向用户的一句话说明（前端直接展示）。 */
    private String notice;
}
