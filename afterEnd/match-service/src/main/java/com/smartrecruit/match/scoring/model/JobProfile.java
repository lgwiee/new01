package com.smartrecruit.match.scoring.model;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 打分引擎的岗位侧输入（纯数据）。
 *
 * <p>字段与 {@code JobDetailDTO} 一一对应，唯一多出来的是 {@link #skills}：
 * 由 {@code JobDetailDTO.id} 去 {@code job_skill} + {@code skill_tag} 装配出的带 ID 的技能要求。
 * 之所以不直接读 {@code JobDetailDTO.skills}（只有名字），是因为相近技能匹配要对
 * {@code skill_relation} 做 ID 查表。
 */
@Data
public class JobProfile {

    private Long id;

    private String title;

    private String companyName;

    private String city;

    private String salaryRange;

    private String experienceRequired;

    private String educationRequired;

    private String description;

    /** 岗位要求的技能，顺序 = {@code job_skill.id} 升序，即 JD 技能列表里的原始排位。 */
    private List<JobSkillRef> skills = new ArrayList<>();
}
