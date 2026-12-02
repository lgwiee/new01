package com.smartrecruit.job.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.security.UserStatusChecker;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.job.service.JobService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/job/admin")
public class JobIndustryController {
    private final JobService jobService;
    private final UserStatusChecker userStatusChecker;

    @GetMapping("/industry-distribution")
    public Result<List<Map<String, Object>>> industryDistribution(
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        if (!TokenAuth.isAdmin(authorization)) {
            return TokenAuth.forbidden();
        }
        if (userStatusChecker.check(userId) == UserStatusChecker.Status.DISABLED) {
            return Result.error(ResultCode.USER_DISABLED.getCode(), ResultCode.USER_DISABLED.getMessage());
        }
        return Result.success(jobService.industryDistribution());
    }
}
