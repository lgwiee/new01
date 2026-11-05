package com.smartrecruit.match.mapper;

import com.smartrecruit.match.scoring.model.JobSkillRow;
import com.smartrecruit.match.scoring.model.ResumeSkillRow;
import com.smartrecruit.match.scoring.model.SkillRelationRow;
import com.smartrecruit.match.scoring.model.SkillTagRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * P1 五维匹配所需的<b>只读</b>数据访问。
 *
 * <p><b>为什么 match-service 直接读这几张表，而不是全部走 Feign：</b>
 * 打分需要三类数据 —— 简历技能（{@code resume_skill}）、岗位技能与权重（{@code job_skill}）、
 * 技能关系图（{@code skill_relation} + {@code skill_tag}）。其中
 * <ul>
 *   <li>{@code job_skill} / {@code skill_tag} 已经在 job-service 里被直读（见 JobSkillMapper）；</li>
 *   <li>{@code skill_relation} <b>没有任何服务对外暴露过它</b>，毕业设计口径里的"知识图谱"就是这张表；</li>
 *   <li>批量推荐要给 43 个岗位打分，逐个走 Feign 就是 43 次跨服务往返，而这里一条 SQL 就能把
 *       235 行 {@code job_skill} 全取回来。</li>
 * </ul>
 * 本项目六个业务微服务共用同一个 {@code smart_resume} 库（见各服务 application.yaml），
 * 因此这里只做<b>读取</b>、不写、也不承担这些表的 owner 职责。不引入任何新依赖。
 */
@Mapper
public interface ScoringDataMapper {

    /** 全部技能标签，用于按名字反查 ID（91 行以下规模，一次性载入内存）。 */
    @Select("SELECT id, tag_name, category FROM skill_tag")
    List<SkillTagRow> selectAllSkillTags();

    /** 全部技能关系。当前 60 行，直接整表取回构建内存关系图。 */
    @Select("SELECT parent_skill_id, child_skill_id, relation_type, weight FROM skill_relation")
    List<SkillRelationRow> selectAllRelations();

    /**
     * 全部岗位的技能要求（235 行）。
     *
     * <p>一次性取回而不是按 jobId 过滤：推荐场景本来就要给全部在招岗位打分，
     * 按 job_id 循环查会变成 N+1；而 235 行的一次查询成本远低于任何网络往返。
     */
    @Select("SELECT js.job_id AS job_id, js.skill_id AS skill_id, st.tag_name AS skill_name, js.weight AS weight "
            + "FROM job_skill js JOIN skill_tag st ON st.id = js.skill_id "
            + "ORDER BY js.job_id, js.id")
    List<JobSkillRow> selectAllJobSkills();

    /** 某份简历的技能标签。 */
    @Select("SELECT rs.skill_id AS skill_id, st.tag_name AS skill_name "
            + "FROM resume_skill rs JOIN skill_tag st ON st.id = rs.skill_id "
            + "WHERE rs.resume_id = #{resumeId} ORDER BY rs.id")
    List<ResumeSkillRow> selectResumeSkills(@Param("resumeId") Long resumeId);

    /** 某份简历的学历（可能多条，取最高的一条由调用方决定）。 */
    @Select("SELECT degree FROM resume_education "
            + "WHERE resume_id = #{resumeId} AND degree IS NOT NULL AND degree <> ''")
    List<String> selectResumeDegrees(@Param("resumeId") Long resumeId);

    /** 某份简历的工作经历时间段原文，如 {@code 2025-09 ~ 2026-01}。 */
    @Select("SELECT duration FROM resume_work_experience WHERE resume_id = #{resumeId}")
    List<String> selectResumeWorkDurations(@Param("resumeId") Long resumeId);

    /** 某份简历的教育/工作描述，拼进 resumeText 供"推断类要求"做文本命中。 */
    @Select("SELECT description FROM resume_education WHERE resume_id = #{resumeId}")
    List<String> selectResumeEducationDescriptions(@Param("resumeId") Long resumeId);

    /** 某份简历的工作内容描述，拼进 resumeText。 */
    @Select("SELECT description FROM resume_work_experience WHERE resume_id = #{resumeId}")
    List<String> selectResumeWorkDescriptions(@Param("resumeId") Long resumeId);
}
