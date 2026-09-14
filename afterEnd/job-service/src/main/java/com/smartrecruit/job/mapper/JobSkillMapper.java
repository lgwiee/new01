package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.job.entity.JobSkill;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface JobSkillMapper extends BaseMapper<JobSkill> {

    /**
     * 取某个岗位关联的技能标签 ID 列表，供 JobServiceImpl.getJobDetail 组装技能名。
     *
     * <p>原先这个方法只有声明没有实现（既无 @Select 也无对应 XML 语句），
     * MyBatis 在调用时报 "Invalid bound statement (not found)"，
     * 被 service 层 catch 后表现为 /api/job/detail/{jobId} 恒返回"职位不存在"。
     */
    @Select("SELECT skill_id FROM job_skill WHERE job_id = #{jobId}")
    List<Long> selectSkillIdsByJobId(@Param("jobId") Long jobId);
}