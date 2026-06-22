package com.smartrecruit.match.feign;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "job-service", path = "/api/job")
public interface JobFeignClient {

    @GetMapping("/detail/{jobId}")
    Result<JobDetailDTO> getJobDetail(@PathVariable("jobId") Long jobId);
}
