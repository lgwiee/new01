package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.job.entity.Job;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface JobMapper extends BaseMapper<Job> {

    IPage<Job> searchJobs(Page<Job> page, 
                          @Param("keyword") String keyword,
                          @Param("city") String city,
                          @Param("experience") String experience,
                          @Param("education") String education);
}