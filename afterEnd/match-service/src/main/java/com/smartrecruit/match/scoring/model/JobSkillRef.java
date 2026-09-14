package com.smartrecruit.match.scoring.model;

import lombok.Data;

/**
 * 岗位要求的一条技能（来自 {@code job_skill} 与 {@code skill_tag} 的真实关联）。
 *
 * <p>与 {@code JobDetailDTO.skills}（只是一个技能名字符串列表）的区别：这里带
 * <b>技能 ID</b>（用 {@code skill_relation} 做相近技能匹配必须有 ID）与
 * <b>权重</b>（{@code job_skill.weight}），并靠列表顺序保留 JD 里的"排位"信息。
 */
@Data
public class JobSkillRef {

    private Long skillId;

    private String skillName;

    /** {@code job_skill.weight}，当前库里 235 行全部为 1；保留字段是为了将来能区分主次技能。 */
    private Integer weight;
}
