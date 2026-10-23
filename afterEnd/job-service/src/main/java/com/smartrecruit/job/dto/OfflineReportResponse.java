package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 标注提交结果（T107）：{@code {reportId, remainingToday}}，另带两个前端要用的状态位。
 *
 * <p>工单只要求 {@code {reportId, remainingToday}}，多出来的 {@code duplicate} / {@code status}
 * 是为了让"重复标注"这件事<b>可区分</b>：接口按要求幂等返回既有记录而不报错，
 * 但用户点第二下时前端要说"你之前标过了"，而不是"标注成功"——
 * 后端不告诉它这是不是新记录，它就只能猜。
 */
@Data
public class OfflineReportResponse {

    /** 标注记录 id。重复标注时返回的是<b>既有那条</b>的 id。 */
    private Long reportId;

    /** 今天还能标几条（= 10 − 今日已用），最小 0。 */
    private Integer remainingToday;

    /** true = 命中唯一键，本次没有新增记录（幂等返回既有记录）。 */
    private boolean duplicate;

    /** 这条记录的当前状态：0 待核实 / 1 确认下架 / 2 驳回 / 3 重复忽略。 */
    private Integer status;

    /** 给用户看的一句话（前端可直接展示）。 */
    private String message;
}
