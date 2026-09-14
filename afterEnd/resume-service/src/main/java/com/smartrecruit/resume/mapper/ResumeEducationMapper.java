package com.smartrecruit.resume.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.resume.entity.ResumeEducation;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface ResumeEducationMapper extends BaseMapper<ResumeEducation> {

    List<ResumeEducation> selectByResumeId(Long resumeId);
}
