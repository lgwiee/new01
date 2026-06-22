package com.smartrecruit.resume.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.resume.entity.ResumeExperience;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface ResumeExperienceMapper extends BaseMapper<ResumeExperience> {

    List<ResumeExperience> selectByResumeId(Long resumeId);
}