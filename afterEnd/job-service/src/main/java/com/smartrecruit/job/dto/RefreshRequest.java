package com.smartrecruit.job.dto;

import lombok.Data;

import java.util.List;

/**
 * T23 / P1「生成刷新计划」的入参。
 *
 * <p><b>这个接口不采集任何东西。</b>它只回答"该刷哪些、用什么关键词去搜"。
 * 真正的采集必须走既有链路并受窗口时刻表约束 —— 把"出计划"和"执行采集"拆开，
 * 是为了让风控约束不可能被一次接口调用绕过。
 */
@Data
public class RefreshRequest {

    /**
     * 刷新原因：missing_industry / missing_scale / stale。必填。
     */
    private String reason;

    /**
     * 指定刷新的岗位 ID。传了就以它为准（顺序即返回顺序，保证幂等）；
     * 不传则按 reason 从候选列表头部取 limit 条。
     */
    private List<Long> jobIds;

    /** 不传 jobIds 时的取用条数，上限 20。 */
    private Integer limit;
}
