package com.smartrecruit.resume.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.resume.entity.ResumeWorkExperience;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface ResumeWorkExperienceMapper extends BaseMapper<ResumeWorkExperience> {

    List<ResumeWorkExperience> selectByResumeId(Long resumeId);
}
