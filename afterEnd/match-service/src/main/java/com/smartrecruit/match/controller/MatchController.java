package com.smartrecruit.match.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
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

    /**
     * 保存匹配记录（T54/C-5）。
     *
     * <p><b>改前的状态</b>：{@code userId} 直接取自请求体，前端传谁就是谁 ——
     * 任何人都能把一条匹配记录<b>写到别人名下</b>（写越权）。这是本次唯一一条
     * "能改数据"的写越权，虽然只污染记录归属、不泄露隐私，但性质与
     * {@code PUT /api/user/{id}/blacklist} 是同一类。
     *
     * <p><b>改法</b>：{@code userId} 一律以 token 为准，
     * <b>请求体里传来的 userId 直接忽略</b>（不是"校验它是否等于 token 里的"，
     * 而是根本不看它 —— 少一条分支就少一处判断错的可能）。
     *
     * <p><b>会不会打断演示</b>：不会。正常路径下前端传的就是本人的 userId
     * （{@code MatchRecommend.vue} 从 {@code /api/user/info} 取的），与 token 一致；
     * 且当前前端页面<b>并没有</b>实际调用 {@code saveMatch}（只有 {@code api/match.js} 里的定义）。
     */
    @PostMapping("/save")
    public Result<MatchResponse> saveMatch(@RequestBody MatchRequest request,
                                           @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                           String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
        }
        request.setUserId(currentUserId);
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

    /**
     * 某人的匹配历史。
     *
     * <p><b>T51/E3</b>：原来不读 Authorization，任何人拼一个 userId 就能列出别人的
     * 匹配记录（看过哪些岗位、分数多少）。现在要求：本人或管理员（role=1）。
     *
     * <p><b>为什么不会影响演示</b>：前端 {@code MatchRecommend.vue} 的
     * {@code loadHistory()} 是先 {@code fetchUserInfo()} 拿到 userId、
     * 拿不到就提示"请先登录"，因此正常路径一定带着本人的 token。
     */
    @GetMapping("/user/{userId}")
    public Result<List<MatchRecord>> getUserMatches(@PathVariable Long userId,
                                                    @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                                    String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
        }
        boolean owner = currentUserId.equals(userId);
        boolean admin = "1".equals(resolveRole(authorization));
        if (!owner && !admin) {
            log.warn("越权读取匹配历史被拒绝：目标 userId={}, 请求方 userId={}", userId, currentUserId);
            return Result.error(ResultCode.FORBIDDEN.getCode(), ResultCode.FORBIDDEN.getMessage());
        }
        List<MatchRecord> matches = matchService.getUserMatches(userId);
        return Result.success(matches);
    }

    private String resolveRole(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return null;
        }
        String token = authorization;
        if (token.startsWith(JwtUtils.TOKEN_PREFIX)) {
            token = token.substring(JwtUtils.TOKEN_PREFIX.length());
        }
        return JwtUtils.getRole(token);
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

    /**
     * 单条匹配记录（含 {@code scoreDetail}）（T54/C-4）。
     *
     * <p><b>改前的状态</b>：不读 Authorization，拼一个自增 matchId 就能读到
     * 别人的匹配明细（看过哪个岗位、各项得分怎么来的）。不含姓名手机，
     * 但属于"别人的行为数据"。
     *
     * <p><b>改法</b>：与 {@code GET /api/match/user/{userId}}（T51/E3）同一口径 ——
     * 本人或管理员可读，其余 403。
     *
     * <p><b>会不会打断演示</b>：不会。全仓搜过，前端<b>没有页面</b>调这个端点
     * （只有 {@code api/match.js} 里的 {@code getMatchDetail} 定义），也没有 Feign 调用方。
     */
    @GetMapping("/{matchId}")
    public Result<MatchRecord> getMatchDetail(@PathVariable Long matchId,
                                              @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                              String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
        }
        MatchRecord match = matchService.getMatchDetail(matchId);
        if (match == null) {
            // 用业务码 900（"匹配记录不存在"），不要拿 500 表示"没找到" ——
            // 500 会被读成服务器出错，而这里只是一个正常的查无此记录。
            return Result.error(ResultCode.MATCH_NOT_FOUND.getCode(), ResultCode.MATCH_NOT_FOUND.getMessage());
        }
        if (!currentUserId.equals(match.getUserId()) && !"1".equals(resolveRole(authorization))) {
            log.warn("越权读取匹配记录被拒绝：matchId={}, ownerUserId={}, 请求方 userId={}",
                    matchId, match.getUserId(), currentUserId);
            return Result.error(ResultCode.FORBIDDEN.getCode(), ResultCode.FORBIDDEN.getMessage());
        }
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
