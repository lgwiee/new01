package com.smartrecruit.match.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 诊断结果里的一条技能（命中或缺失）。
 *
 * <p>字段顺序与工单示例逐字对齐：{@code {"id":12,"name":"Java","weight":3}}。
 * 前端 chips 只显示 {@code name}，{@code weight} 仅用于 hover 提示"该岗位把它看得多重"。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DiagnoseSkillView {

    private Long id;

    private String name;

    /** 岗位侧权重；{@code job_skill.weight} 为 NULL 时按 1 计（与计算口径一致）。 */
    private Integer weight;
}
