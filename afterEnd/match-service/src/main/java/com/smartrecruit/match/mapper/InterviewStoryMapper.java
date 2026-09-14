package com.smartrecruit.match.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.match.dto.ResumeFact;
import com.smartrecruit.match.entity.InterviewStory;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 经历素材库（T16/P3）的数据访问。
 *
 * <p>前半段是 {@code interview_story} 自己的增删改查；
 * 后半段是"AI 草稿要从哪里取材"——**只读**地取简历里已有的真实经历。
 * 之所以把两者放一个 Mapper：它们服务同一个功能，且都是这边独有的访问需求，
 * 单独再拆一个 Mapper 只会多一个文件而不会多一分清晰。
 */
@Mapper
public interface InterviewStoryMapper extends BaseMapper<InterviewStory> {

    /** 某用户的全部素材，最近改动的在前。 */
    @Select("SELECT * FROM interview_story WHERE user_id = #{userId} ORDER BY updated_at DESC, id DESC")
    List<InterviewStory> selectByUserId(@Param("userId") Long userId);

    /** 某用户某类素材（按表达角度筛选）。 */
    @Select("SELECT * FROM interview_story WHERE user_id = #{userId} AND question_type = #{questionType} "
            + "ORDER BY updated_at DESC, id DESC")
    List<InterviewStory> selectByUserAndType(@Param("userId") Long userId,
                                             @Param("questionType") String questionType);

    /** 某用户已有素材总数（健康度/统计用）。 */
    @Select("SELECT COUNT(*) FROM interview_story WHERE user_id = #{userId}")
    int countByUserId(@Param("userId") Long userId);

    // ==================== 草稿取材：简历里的真实经历（只读） ====================

    /** 该用户最新一份简历的 id（草稿默认取材对象）。没有简历时返回 null。 */
    @Select("SELECT id FROM resume WHERE user_id = #{userId} ORDER BY id DESC LIMIT 1")
    Long selectLatestResumeId(@Param("userId") Long userId);

    /** 该简历是否属于该用户 —— 防止拿别人的 resumeId 去生成草稿（越权取材）。返回 1 表示属于。 */
    @Select("SELECT COUNT(*) FROM resume WHERE id = #{resumeId} AND user_id = #{userId}")
    int countResumeOwnedBy(@Param("resumeId") Long resumeId, @Param("userId") Long userId);

    /** 简历主表的一句话自评，作为草稿的补充背景。 */
    @Select("SELECT summary FROM resume WHERE id = #{resumeId}")
    String selectResumeSummary(@Param("resumeId") Long resumeId);

    /**
     * 简历里的工作/实习经历。
     *
     * <p>{@code description} 常常是一段没有结构的话 —— 这正是 AI 草稿的价值所在：
     * 把它拆成 S/T/A/R。但**只能拆、不能补**，补出来的内容要么留空、要么标成待补充。
     */
    @Select("SELECT COALESCE(company_name,'') AS title, COALESCE(position,'') AS sub_title, "
            + "COALESCE(duration,'') AS duration, COALESCE(description,'') AS description "
            + "FROM resume_work_experience WHERE resume_id = #{resumeId} ORDER BY id")
    List<ResumeFact> selectWorkFacts(@Param("resumeId") Long resumeId);

    /** 简历里的教育经历（在校生的"项目/课程"经常写在这里）。 */
    @Select("SELECT COALESCE(school_name,'') AS title, COALESCE(major,'') AS sub_title, "
            + "COALESCE(duration,'') AS duration, COALESCE(description,'') AS description "
            + "FROM resume_education WHERE resume_id = #{resumeId} ORDER BY id")
    List<ResumeFact> selectEducationFacts(@Param("resumeId") Long resumeId);
}
