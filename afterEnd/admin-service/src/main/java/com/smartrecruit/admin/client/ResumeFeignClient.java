package com.smartrecruit.admin.client;

import com.smartrecruit.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

/**
 * 调用 resume-service，取简历解析的统计与列表。
 */
@FeignClient(name = "resume-service")
public interface ResumeFeignClient {

    @GetMapping("/api/resume/parse-summary")
    Result<Map<String, Object>> parseSummary();

    @GetMapping("/api/resume/parse-stats")
    Result<List<Map<String, Object>>> parseStats(@RequestParam("days") int days);

    @GetMapping("/api/resume/admin/list")
    Result<List<Map<String, Object>>> adminList();
}
