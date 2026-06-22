package com.smartrecruit.resume.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.resume.entity.Resume;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface ResumeMapper extends BaseMapper<Resume> {

    List<Resume> selectByUserId(Long userId);
}