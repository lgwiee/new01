package com.smartrecruit.job.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.job.dto.JobDetailResponse;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import com.smartrecruit.job.mapper.SkillTagMapper;
import com.smartrecruit.job.service.JobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class JobServiceImpl implements JobService {

    private final JobMapper jobMapper;
    private final JobSkillMapper jobSkillMapper;
    private final SkillTagMapper skillTagMapper;

    @Override
    public IPage<Job> searchJobs(JobQueryRequest request) {
        Page<Job> page = new Page<>(
                request.getPage() != null ? request.getPage() : 1,
                request.getSize() != null ? request.getSize() : 10
        );

        return jobMapper.searchJobs(
                page,
                request.getKeyword(),
                request.getCity(),
                request.getExperience(),
                request.getEducation()
        );
    }

    @Override
    public JobDetailResponse getJobDetail(Long jobId) {
        Job job = jobMapper.selectById(jobId);
        if (job == null) {
            throw new RuntimeException(ResultCode.JOB_NOT_FOUND.getMessage());
        }

        List<Long> skillIds = jobSkillMapper.selectSkillIdsByJobId(jobId);
        List<String> skills = skillIds.isEmpty() 
                ? Collections.emptyList() 
                : skillTagMapper.selectTagNamesByIds(skillIds);

        JobDetailResponse response = new JobDetailResponse();
        response.setId(job.getId());
        response.setSource(job.getSource());
        response.setSourceUrl(job.getSourceUrl());
        response.setTitle(job.getTitle());
        response.setCompanyName(job.getCompanyName());
        response.setCity(job.getCity());
        response.setSalaryRange(job.getSalaryRange());
        response.setExperienceRequired(job.getExperienceRequired());
        response.setEducationRequired(job.getEducationRequired());
        response.setWelfare(job.getWelfare());
        response.setDescription(job.getDescription());
        response.setPublishedAt(job.getPublishedAt());
        response.setSkills(skills);

        return response;
    }
}