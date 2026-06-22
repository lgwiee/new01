package com.smartrecruit.match.feign;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "resume-service", path = "/api/resume")
public interface ResumeFeignClient {

    @GetMapping("/{id}")
    Result<ResumeDTO> getResumeById(@PathVariable("id") Long id);
}
