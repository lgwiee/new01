package com.smartrecruit.match.scoring.model;

import lombok.Data;

/**
 * {@code SELECT skill_id, COUNT(*) FROM job_skill GROUP BY skill_id} 的一行映射。
 *
 * <p>T211 用它给"缺失技能"做第二关键字排序：权重一样时，越是被大量岗位要求的技能
 * 越该排在前面（用户补一个技能，对更多岗位都有用）。
 */
@Data
public class SkillFrequencyRow {

    private Long skillId;

    /** 该技能在 {@code job_skill} 里出现的岗位条数。 */
    private Integer cnt;
}
