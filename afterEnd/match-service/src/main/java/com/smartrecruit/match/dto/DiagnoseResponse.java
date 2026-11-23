package com.smartrecruit.match.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 简历诊断（T211 / 对照 docs/prompts/03-resume-diagnose.md）。
 *
 * <p><b>先算数，再说话</b>：{@link #coverage} 是纯集合运算的结果，可以用一条 SQL 复核；
 * v1 <b>不调模型</b>，所以 {@link #advice} 默认是空数组 —— 前端在没有 advice 时不渲染建议区。
 *
 * <p>三个"没有"必须能区分开，它们的含义完全不同：
 * <ul>
 *   <li>{@code coverage = null} + {@code reason = "no_job_skill"}：<b>岗位没有技能数据</b>，
 *       算不出来 —— 不许退化成"用标题猜技能"，那会把一个数据缺口说成一个结论；</li>
 *   <li>{@code coverage = 0} 且 {@code hitSkills} 为空、{@code advice} 有"先完善技能"：
 *       <b>简历没有技能数据</b>，覆盖率是真的 0；</li>
 *   <li>{@code coverage = 0} 且 {@code missingSkills} 非空、{@code advice} 为空：
 *       双方都有数据，但确实一个都没命中。</li>
 * </ul>
 */
@Data
public class DiagnoseResponse {

    /** 覆盖率，保留两位小数；岗位无技能数据时为 {@code null}。 */
    private Double coverage;

    private List<DiagnoseSkillView> hitSkills = new ArrayList<>();

    private List<DiagnoseSkillView> missingSkills = new ArrayList<>();

    /** 只有"算不出来"时才非空，目前唯一取值 {@code no_job_skill}。 */
    private String reason;

    /** v1 恒为空数组（不调模型）；简历无技能时会有一条"先完善技能"的提示。 */
    private List<String> advice = new ArrayList<>();

    /** 固定免责声明，前端必须原样显示，不能省略。 */
    private String disclaimer;
}
