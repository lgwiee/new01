package com.smartrecruit.resume.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.resume.entity.ResumeSkill;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface ResumeSkillMapper extends BaseMapper<ResumeSkill> {

    List<ResumeSkill> selectByResumeId(Long resumeId);
}
