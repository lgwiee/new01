package com.smartrecruit.match.controller;

import com.smartrecruit.common.audit.annotation.AuditAction;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.dto.ApplyQueueDraftResponse;
import com.smartrecruit.match.dto.ApplyQueueGreetingRequest;
import com.smartrecruit.match.dto.ApplyQueuePage;
import com.smartrecruit.match.dto.ApplyQueueSearchRequest;
import com.smartrecruit.match.dto.ApplyQueueSearchResult;
import com.smartrecruit.match.dto.ApplyQueueSendRequest;
import com.smartrecruit.match.dto.ApplyQueueStats;
import com.smartrecruit.match.dto.ApplyQueueStatusRequest;
import com.smartrecruit.match.dto.ApplyQueueView;
import com.smartrecruit.match.dto.ApplicationView;
import com.smartrecruit.match.dto.AiLandingResult;
import com.smartrecruit.match.service.ApplyQueueService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 透明投递队列和库内岗位的联动接口。
 *
 * <p><b>身份纪律</b>：userId 只从 Authorization 解析，请求体里没有也不接受 userId。
 *
 * <p><b>写操作的闸门</b>：通过/跳过只改队列表；只有 send 会碰采集端，
 * 而且必须 confirm=true + 先通过 + 24h 未发过，三重校验都在 service 里。
 * 这里不给任何"批量确认"入口 —— 用户的核心诉求就是一次一条、看得见。
 */
@Slf4j
@RestController
@RequestMapping("/api/apply/queue")
@RequiredArgsConstructor
public class ApplyQueueController {

    private final ApplyQueueService applyQueueService;

    @PostMapping("/search")
    public Result<ApplyQueueSearchResult> search(
            @RequestBody(required = false) ApplyQueueSearchRequest request,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        return Result.success(applyQueueService.search(userId, authorization, request));
    }

    @GetMapping
    public Result<ApplyQueuePage> list(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "batchId", required = false) String batchId,
            @RequestParam(value = "source", required = false) String source,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        return Result.success(applyQueueService.list(userId, status, batchId, source, page, size));
    }

    @GetMapping("/stats")
    public Result<ApplyQueueStats> stats(
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        return Result.success(applyQueueService.stats(userId));
    }

    @GetMapping("/{id}")
    public Result<ApplyQueueView> get(
            @PathVariable("id") Long id,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        return userId == null ? TokenAuth.unauthorized() : Result.success(applyQueueService.get(userId, id));
    }

    @PostMapping("/jobs/{jobId}")
    public Result<ApplyQueueView> addJob(
            @PathVariable("jobId") Long jobId,
            @RequestParam(value = "resumeId", required = false) Long resumeId,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        return userId == null ? TokenAuth.unauthorized() : Result.success(applyQueueService.addJob(userId, jobId, resumeId));
    }

    @PostMapping("/{id}/track")
    public Result<ApplicationView> track(
            @PathVariable("id") Long id,
            @RequestParam(value = "matchId", required = false) Long matchId,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        return userId == null ? TokenAuth.unauthorized() : Result.success(applyQueueService.track(userId, id, matchId));
    }

    @PatchMapping("/{id}")
    public Result<ApplyQueueView> changeStatus(
            @PathVariable("id") Long id,
            @RequestBody(required = false) ApplyQueueStatusRequest request,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        return Result.success(applyQueueService.changeStatus(userId, id, request));
    }

    @PostMapping("/{id}/draft")
    public Result<ApplyQueueDraftResponse> draft(
            @PathVariable("id") Long id,
            @RequestParam(value = "resumeId", required = false) Long resumeId,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        return Result.success(applyQueueService.draft(userId, authorization, id, resumeId));
    }

    @PatchMapping("/{id}/greeting")
    public Result<ApplyQueueView> updateGreeting(
            @PathVariable("id") Long id,
            @RequestBody(required = false) ApplyQueueGreetingRequest request,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        return Result.success(applyQueueService.updateGreeting(userId, id, request));
    }

    /** 真实发送：用户点过确认、且服务端校验通过才会走到这里。 */
    @AuditAction(action = "APPLY_SEND", level = "D", target = "APPLY_QUEUE", targetIdParam = "id")
    @PostMapping("/{id}/send")
    public Result<ApplyQueueView> send(
            @PathVariable("id") Long id,
            @RequestBody(required = false) ApplyQueueSendRequest request,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        return Result.success(applyQueueService.send(userId, id, request));
    }

    /**
     * T229 对账补记：把一条已发送的队列行落成投递记录（幂等）。
     *
     * <p>不碰采集端、不发任何东西 —— 给本单上线前就已 SENT 的行、以及人工对账改成 SENT 的行补记用。
     * 身份仍只来自 Authorization；队列行不是 SENT 会被拒绝（{@code code=400}），不产生投递记录。
     */
    @PostMapping("/{id}/sync-application")
    public Result<AiLandingResult> syncApplication(
            @PathVariable("id") Long id,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        return Result.success(applyQueueService.syncApplication(userId, id));
    }
}
