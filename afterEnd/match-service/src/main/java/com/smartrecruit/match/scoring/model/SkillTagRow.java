package com.smartrecruit.match.scoring.model;

import lombok.Data;

/** {@code skill_tag} 的一行映射，用于按名字反查技能 ID。 */
@Data
public class SkillTagRow {

    private Long id;

    private String tagName;

    private String category;
}
