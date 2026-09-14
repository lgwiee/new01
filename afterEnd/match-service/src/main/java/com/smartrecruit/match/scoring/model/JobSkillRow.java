package com.smartrecruit.match.scoring.model;

import lombok.Data;

/** {@code job_skill JOIN skill_tag} 的一行映射。 */
@Data
public class JobSkillRow {

    private Long jobId;

    private Long skillId;

    private String skillName;

    private Integer weight;
}
