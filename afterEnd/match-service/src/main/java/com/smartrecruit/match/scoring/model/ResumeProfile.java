package com.smartrecruit.match.scoring.model;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 打分引擎的简历侧输入（纯数据，不含任何 Spring / DB 依赖）。
 *
 * <p>刻意不直接用 {@code ResumeDTO}：那个 DTO 只有 resume 主表字段，缺少打分真正
 * 需要的三样东西 —— 技能 ID 集合（{@code resume_skill}）、学历（{@code resume_education}）、
 * 工作年限（{@code resume_work_experience}）。把它们装配进这个 profile，引擎才能保持"纯函数"。
 */
@Data
public class ResumeProfile {

    private Long resumeId;

    private String fullName;

    /** 期望城市，如 {@code 长沙}。 */
    private String expectedCity;

    /** 期望薪资原文，如 {@code 15-30K}。 */
    private String expectedSalary;

    /** 自我评价，用于推断类要求的文本命中判断（如"具备 Vue 前端开发能力"）。 */
    private String summary;

    /** 技能 ID 集合，来自 {@code resume_skill}。用 LinkedHashSet 保证遍历顺序稳定（可复现）。 */
    private Set<Long> skillIds = new LinkedHashSet<>();

    /** 技能名集合，与 {@link #skillIds} 一一对应，用于文案展示与文本命中。 */
    private Set<String> skillNames = new LinkedHashSet<>();

    /** 技能 ID → 技能名。相近技能命中时要写"SpringCloud ← Spring"，必须有这张反查表。 */
    private Map<Long, String> skillNameById = new LinkedHashMap<>();

    /** 最高学历原文，如 {@code 大专}；取不到时为 null。 */
    private String degree;

    /** 累计工作月数，由 {@code resume_work_experience.duration} 解析求和。 */
    private int workMonths;

    /** 简历全文（自我评价 + 技能名 + 工作/教育描述），只用于"推断类要求"的文本命中，不参与权重。 */
    private String resumeText;
}
