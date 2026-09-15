package com.smartrecruit.job.dto;

import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * T19 §3.4 可信度统计接口的响应。
 *
 * <p>{@code signalCounts} 是关键：它回答"哪一类问题最多"。
 * 演示时真正有说服力的不是"我们有 5 个等级"，而是
 * "249 条岗位里有 159 条行业为空 —— 这是我们自己的采集缺口"这类具体数字。
 */
@Data
public class CredibilityStatsResponse {

    /** 统计口径：在招岗位（status=1）总数 */
    private int totalJobs;

    /** 各等级计数，每项形如 {level:"L4", label:"信号可疑", count:12} */
    private List<Map<String, Object>> levelCounts;

    /** 各信号的命中条数，每项形如 {code:"ANON_COMPANY", codeLabel:"匿名化公司名", riskLevel:"HIGH", count:21} */
    private List<Map<String, Object>> signalCounts;

    /** 口径说明 */
    private String note;
}
