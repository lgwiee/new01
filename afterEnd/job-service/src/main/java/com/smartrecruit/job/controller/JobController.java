package com.smartrecruit.job.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.job.dto.JobDetailResponse;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.service.JobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequestMapping("/api/job")
@RequiredArgsConstructor
public class JobController {

    private final JobService jobService;

    @GetMapping("/list")
    public Result<IPage<Job>> searchJobs(JobQueryRequest request) {
        IPage<Job> jobs = jobService.searchJobs(request);
        return Result.success(jobs);
    }

    @GetMapping("/detail/{jobId}")
    public Result<JobDetailResponse> getJobDetail(@PathVariable Long jobId) {
        JobDetailResponse detail = jobService.getJobDetail(jobId);
        return Result.success(detail);
    }
}