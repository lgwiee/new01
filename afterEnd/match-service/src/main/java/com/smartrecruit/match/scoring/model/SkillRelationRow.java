package com.smartrecruit.match.scoring.model;

import lombok.Data;

import java.math.BigDecimal;

/** {@code skill_relation} 的一行映射。 */
@Data
public class SkillRelationRow {

    private Long parentSkillId;

    private Long childSkillId;

    /** 1=同义/等价, 2=包含/父子, 3=相关。 */
    private Integer relationType;

    /** 部分匹配系数，0.00–1.00。 */
    private BigDecimal weight;
}
