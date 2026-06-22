package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.job.entity.SkillTag;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface SkillTagMapper extends BaseMapper<SkillTag> {

    List<String> selectTagNamesByIds(List<Long> ids);
}