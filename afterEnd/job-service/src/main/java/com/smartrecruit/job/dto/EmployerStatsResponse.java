package com.smartrecruit.job.dto;

import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * T19 §2.5 覆盖率诊断接口的响应。
 *
 * <p><b>这个接口存在的唯一目的，是让"标注不全"这件事被看见。</b>
 * 需求书要求"答辩时要主动说当前标注覆盖率是多少，这比假装全覆盖更可信"。
 *
 * <p>所以它刻意<b>不只</b>返回身份分布，还返回 {@code industryFilled / totalJobs}
 * —— 行业字段只覆盖了一部分岗位，这是 T17 有意不编造、靠滴灌自然覆盖的结果，
 * 是<b>已知且承认的数据缺口</b>，不是 bug。把它做成接口的一部分，
 * 演示时可以直接打开给老师看，而不是等被问到才承认。
 */
@Data
public class EmployerStatsResponse {

    /** 统计口径：在招岗位（status=1）总数 */
    private int totalJobs;

    /** industry 有值的行数 */
    private int industryFilled;

    /** 行业覆盖率（industryFilled / totalJobs），0–1 之间 */
    private double industryCoverageRate;

    /** 各招聘方身份的计数，每项形如 {type:"HEADHUNTER", label:"猎头代招", count:23} */
    private List<Map<String, Object>> employerTypeCounts;

    /**
     * 计算口径说明，直接展示给用户/老师。
     *
     * <p>为什么不写死在前端：口径会随规则调整而变，写死就会出现"接口已经改了、
     * 页面上的说明还是旧的"这种最误导人的不一致。
     */
    private String note;
}
