package com.smartrecruit.job.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.smartrecruit.job.dto.JobDetailResponse;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.entity.Job;

public interface JobService {

    IPage<Job> searchJobs(JobQueryRequest request);

    JobDetailResponse getJobDetail(Long jobId);
}