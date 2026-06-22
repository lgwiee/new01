package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.job.entity.JobSkill;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface JobSkillMapper extends BaseMapper<JobSkill> {

    List<Long> selectSkillIdsByJobId(Long jobId);
}