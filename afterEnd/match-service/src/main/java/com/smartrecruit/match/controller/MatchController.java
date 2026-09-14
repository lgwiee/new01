package com.smartrecruit.match.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.dto.MatchExplainRequest;
import com.smartrecruit.match.dto.MatchExplainResponse;
import com.smartrecruit.match.dto.MatchRequest;
import com.smartrecruit.match.dto.MatchResponse;
import com.smartrecruit.match.dto.RecommendDetailResponse;
import com.smartrecruit.match.dto.RecommendItem;
import com.smartrecruit.match.dto.RecommendRequest;
import com.smartrecruit.match.entity.MatchRecord;
import com.smartrecruit.match.service.MatchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api/match")
@RequiredArgsConstructor
public class MatchController {

    private final MatchService matchService;

    @PostMapping("/calculate")
    public Result<MatchResponse> calculateMatch(@RequestBody MatchRequest request) {
        MatchResponse response = matchService.calculateMatch(request);
        return Result.success(response);
    }

    @PostMapping("/save")
    public Result<MatchResponse> saveMatch(@RequestBody MatchRequest request) {
        MatchResponse response = matchService.saveOrUpdateMatch(request);
        return Result.success(response);
    }

    /**
     * 智能推荐：拿一份简历对全部在招岗位批量打分，按分数倒序返回。
     *
     * <p>对应前端 {@code MatchRecommend.vue}（此前后端没有这个接口，页面是死的）。
     * 只算不存，需要落库时前端另调 {@code /api/match/save}。
     */
    @PostMapping("/recommend")
    public Result<List<RecommendItem>> recommend(@RequestBody RecommendRequest request) {
        List<RecommendItem> items = matchService.recommend(request);
        return Result.success(items);
    }

    /**
     * 单条推荐详情，对应前端 {@code MatchDetail.vue}。
     *
     * <p>路径有 3 段，与下面的 {@code GET /{matchId}}（1 段）不会互相抢占。
     */
    @GetMapping("/recommend/{resumeId}/{jobId}")
    public Result<RecommendDetailResponse> recommendDetail(@PathVariable Long resumeId,
                                                           @PathVariable Long jobId) {
        RecommendDetailResponse response = matchService.getRecommendDetail(resumeId, jobId);
        return Result.success(response);
    }

    @GetMapping("/user/{userId}")
    public Result<List<MatchRecord>> getUserMatches(@PathVariable Long userId) {
        List<MatchRecord> matches = matchService.getUserMatches(userId);
        return Result.success(matches);
    }

    /**
     * AI 增强解读（T16/P2）：匹配理由 / 面试准备建议 / 简历改进建议。
     *
     * <p><b>设计上永不失败</b>：AI 不可用时返回 {@code aiAvailable=false} + 原因，
     * 规则匹配结论照常返回，页面其余部分必须正常（需求书 5.4）。
     *
     * <p>Authorization 头原样透传给 user-service —— 由它决定"用谁的 Key、扣谁的免费额度"，
     * 所以这里解析出的 userId 只是给 match-service 自己判断"有没有登录"用的。
     */
    @PostMapping("/explain")
    public Result<MatchExplainResponse> explain(@RequestBody MatchExplainRequest request,
                                                @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                                String authorization) {
        return Result.success(matchService.explain(authorization, resolveUserId(authorization), request));
    }

    /**
     * 从 Authorization 头解析 userId。
     *
     * <p>与 user-service 的写法不同：这里解析失败<b>不抛异常</b>，而是返回 null——
     * explain 是"可有可无的增强"，未登录时应该拿到一条温和的降级提示，
     * 而不是一个 401（那会让 MatchDetail 页面直接报错，违背优雅降级的要求）。
     */
    private Long resolveUserId(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return null;
        }
        String token = authorization;
        if (token.startsWith(JwtUtils.TOKEN_PREFIX)) {
            token = token.substring(JwtUtils.TOKEN_PREFIX.length());
        }
        return JwtUtils.getUserId(token);
    }

    @GetMapping("/{matchId}")
    public Result<MatchRecord> getMatchDetail(@PathVariable Long matchId) {
        MatchRecord match = matchService.getMatchDetail(matchId);
        return Result.success(match);
    }

    @PutMapping("/favorite/{matchId}")
    public Result<Void> toggleFavorite(@PathVariable Long matchId) {
        matchService.toggleFavorite(matchId);
        return Result.success(null);
    }

    @PutMapping("/ignore/{matchId}")
    public Result<Void> toggleIgnore(@PathVariable Long matchId) {
        matchService.toggleIgnore(matchId);
        return Result.success(null);
    }
}
