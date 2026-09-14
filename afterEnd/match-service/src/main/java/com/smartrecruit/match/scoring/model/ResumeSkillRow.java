package com.smartrecruit.match.scoring.model;

import lombok.Data;

/** {@code resume_skill JOIN skill_tag} 的一行映射。 */
@Data
public class ResumeSkillRow {

    private Long skillId;

    private String skillName;
}
