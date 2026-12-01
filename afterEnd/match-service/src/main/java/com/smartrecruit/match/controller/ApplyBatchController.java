package com.smartrecruit.match.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.service.ApplyBatchService;
import com.smartrecruit.match.service.ApplyBatchService.Confirmed;
import com.smartrecruit.match.service.ApplyBatchService.Criteria;
import com.smartrecruit.match.service.ApplyBatchService.Platform;
import com.smartrecruit.match.service.ApplyBatchService.Preview;
import com.smartrecruit.match.service.ApplyBatchService.Search;
import com.smartrecruit.match.service.ApplyBatchService.Selection;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/apply/batches")
@RequiredArgsConstructor
public class ApplyBatchController {

    private final ApplyBatchService batches;

    @PostMapping("/searches")
    public Result<Search> start(@RequestBody Criteria criteria,
                                @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        return userId == null ? TokenAuth.unauthorized() : Result.success(batches.start(userId, criteria));
    }

    @PostMapping("/searches/{id}/platforms/{platform}")
    public Result<Preview> searchPlatform(
            @PathVariable("id") UUID id, @PathVariable("platform") Platform platform,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        try {
            return Result.success(batches.searchPlatform(userId, id, platform));
        } catch (IllegalStateException e) {
            return Result.error(502, e.getMessage());
        }
    }

    @PostMapping("/searches/{id}/platforms/{platform}/ingest")
    public Result<Preview> retryIngest(
            @PathVariable("id") UUID id, @PathVariable("platform") Platform platform,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        try {
            return Result.success(batches.retryIngest(userId, id, platform));
        } catch (IllegalStateException e) {
            return Result.error(502, e.getMessage());
        }
    }

    public record ConfirmRequest(List<Selection> selections) {
    }

    @PostMapping("/searches/{id}/confirm")
    public Result<Confirmed> confirm(
            @PathVariable("id") UUID id, @RequestBody ConfirmRequest request,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        return userId == null ? TokenAuth.unauthorized() : Result.success(batches.confirm(userId, id, request.selections()));
    }

    @GetMapping("/{id}")
    public Result<Confirmed> get(@PathVariable("id") UUID id,
                                 @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        return userId == null ? TokenAuth.unauthorized() : Result.success(batches.getConfirmed(userId, id));
    }
}
