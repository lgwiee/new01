package com.smartrecruit.match.mapper;

import com.smartrecruit.match.scoring.model.JobSkillRow;
import com.smartrecruit.match.scoring.model.ResumeSkillRow;
import com.smartrecruit.match.scoring.model.SkillFrequencyRow;
import com.smartrecruit.match.scoring.model.SkillRelationRow;
import com.smartrecruit.match.scoring.model.SkillTagRow;
import com.smartrecruit.match.scoring.model.WorkFactRow;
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

    // ==================== T211：简历诊断 / 招呼语草稿新增的只读查询 ====================
    //
    // 三个方法都只读、都按"一对简历×岗位"取数，不参与批量推荐那条路径：
    // 诊断与草稿是用户点一次算一次的单条操作，绝不能复用 selectAllJobSkills
    // （那会把全库 7300+ 行 job_skill 拉回来，只为算一个岗位的 11 个技能）。

    /**
     * 单个岗位的技能要求（含权重），顺序即 {@code job_skill.id} 升序。
     *
     * <p>顺序有意义：诊断接口对"同权重的缺失技能"要按 skill 在 {@code job_skill}
     * 里出现的频次再排一次，而频次相同时保持 JD 原始排位（id 升序）作为最终兜底，
     * 这样同一对简历-岗位每次调用得到完全相同的顺序（可复现）。
     */
    @Select("SELECT js.job_id AS job_id, js.skill_id AS skill_id, st.tag_name AS skill_name, js.weight AS weight "
            + "FROM job_skill js JOIN skill_tag st ON st.id = js.skill_id "
            + "WHERE js.job_id = #{jobId} ORDER BY js.id")
    List<JobSkillRow> selectJobSkills(@Param("jobId") Long jobId);

    /**
     * 指定技能在全库岗位里的出现频次，用于"缺失技能排序"的第二关键字。
     *
     * <p>只查传进来的那几个 skillId（一个岗位 ~10 个），不做整表 GROUP BY：
     * 整表聚合会给每次诊断稳定地加一条扫 7300 行的 SQL，而结果只有排序时会用到。
     * 调用方必须保证 {@code skillIds} 非空 —— MyBatis 的 {@code foreach} 在空集合上会
     * 拼出 {@code IN ()} 这种非法 SQL，本方法的调用点已在那里挡了一次。
     */
    @Select("<script>SELECT skill_id AS skill_id, COUNT(*) AS cnt FROM job_skill "
            + "WHERE skill_id IN "
            + "<foreach collection='skillIds' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
            + "GROUP BY skill_id</script>")
    List<SkillFrequencyRow> selectSkillFrequencies(@Param("skillIds") List<Long> skillIds);

    /**
     * 某份简历最近的一段工作经历（职位 / 公司 / 时间段），按 id 倒序取一条。
     *
     * <p>招呼语草稿只需要"最近一段"，不需要全部经历 —— 给模型的事实越少，
     * 它自由发挥的空间越小（这是"不许编造"的第一道物理约束，比提示词更可靠）。
     */
    @Select("SELECT company_name, position, duration FROM resume_work_experience "
            + "WHERE resume_id = #{resumeId} ORDER BY id DESC LIMIT 1")
    List<WorkFactRow> selectLatestWorkFact(@Param("resumeId") Long resumeId);
}
