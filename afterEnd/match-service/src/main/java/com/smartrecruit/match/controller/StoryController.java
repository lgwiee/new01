package com.smartrecruit.match.controller;

import com.smartrecruit.common.enums.StoryQuestionType;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.dto.StoryCreateRequest;
import com.smartrecruit.match.dto.StoryDraftRequest;
import com.smartrecruit.match.dto.StoryDraftResponse;
import com.smartrecruit.match.entity.InterviewStory;
import com.smartrecruit.match.service.InterviewStoryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 经历素材库接口（T16/P3，面向在校生）。
 *
 * <p>两条通道泾渭分明：
 * <ul>
 *   <li>{@code POST /api/story/draft} —— 取 AI 草稿，**只读不写库**；</li>
 *   <li>{@code POST /api/story} —— 入库，**必须带 confirmed=true**。</li>
 * </ul>
 * 需求书要求"必须用户确认后才入库，不许自动编造经历"，
 * 落到接口上就是这两个端点之间没有第三条路。
 *
 * <p>{@code /draft} 会原样透传 Authorization 给 user-service，
 * 由它决定"用谁的 Key、扣谁的免费额度"（P2 的链路），match-service 不碰 Key。
 */
@Slf4j
@RestController
@RequestMapping("/api/story")
@RequiredArgsConstructor
public class StoryController {

    private final InterviewStoryService interviewStoryService;

    /** 我的素材列表（可按问题类型筛选）。 */
    @GetMapping
    public Result<List<InterviewStory>> list(
            @RequestParam(value = "questionType", required = false) String questionType,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = resolveUserId(authorization);
        if (userId == null) {
            return Result.error(ResultCode.UNAUTHORIZED);
        }
        return Result.success(interviewStoryService.list(userId, questionType));
    }

    /** 单条素材详情。 */
    @GetMapping("/{storyId}")
    public Result<InterviewStory> get(
            @PathVariable Long storyId,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = resolveUserId(authorization);
        if (userId == null) {
            return Result.error(ResultCode.UNAUTHORIZED);
        }
        return Result.success(interviewStoryService.get(userId, storyId));
    }

    /**
     * 从简历生成 STAR 草稿（不写库）。
     *
     * <p>永不失败：AI 不可用时返回 200 + {@code aiAvailable=false} + 原因，
     * 用户可以立刻改用手写。请求体可空（那就不带任何筛选，取用户最新一份简历）。
     */
    @PostMapping("/draft")
    public Result<StoryDraftResponse> draft(
            @RequestBody(required = false) StoryDraftRequest request,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = resolveUserId(authorization);
        if (userId == null) {
            return Result.error(ResultCode.UNAUTHORIZED);
        }
        return Result.success(interviewStoryService.draft(userId, authorization,
                request == null ? new StoryDraftRequest() : request));
    }

    /** 确认入库（必须 confirmed=true）。 */
    @PostMapping
    public Result<InterviewStory> create(
            @RequestBody StoryCreateRequest request,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = resolveUserId(authorization);
        if (userId == null) {
            return Result.error(ResultCode.UNAUTHORIZED);
        }
        return Result.success(interviewStoryService.create(userId, request));
    }

    /** 修改素材（同样是用户主动提交，所以要带 confirmed=true）。 */
    @PutMapping("/{storyId}")
    public Result<InterviewStory> update(
            @PathVariable Long storyId,
            @RequestBody StoryCreateRequest request,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = resolveUserId(authorization);
        if (userId == null) {
            return Result.error(ResultCode.UNAUTHORIZED);
        }
        return Result.success(interviewStoryService.update(userId, storyId, request));
    }

    /** 删除素材。 */
    @DeleteMapping("/{storyId}")
    public Result<Void> delete(
            @PathVariable Long storyId,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = resolveUserId(authorization);
        if (userId == null) {
            return Result.error(ResultCode.UNAUTHORIZED);
        }
        interviewStoryService.delete(userId, storyId);
        return Result.success(null);
    }

    /** 问题类型字典（前端表单与筛选用）。 */
    @GetMapping("/options")
    public Result<Map<String, Object>> options() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("questionTypes", StoryQuestionType.options());
        data.put("placeholder", com.smartrecruit.match.service.ai.StoryDraftAssistant.PLACEHOLDER);
        return Result.success(data);
    }

    private Long resolveUserId(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return null;
        }
        String token = authorization;
        if (token.startsWith(JwtUtils.TOKEN_PREFIX)) {
            token = token.substring(JwtUtils.TOKEN_PREFIX.length());
        }
        try {
            return JwtUtils.getUserId(token);
        } catch (Exception e) {
            log.warn("解析 Authorization 失败：{}", e.getMessage());
            return null;
        }
    }
}
