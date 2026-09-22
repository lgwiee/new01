package com.smartrecruit.match.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.security.TokenAuth;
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

    /**
     * 单次匹配计算（不落库）（T56/#5）。
     *
     * <p><b>改前的状态</b>：方法签名里没有 Authorization，请求体里的 {@code userId}
     * 由调用方随便填。虽然当前 service 实现只读 {@code resumeId}/{@code jobId}、
     * 并不使用 {@code userId}（所以这条暂时没有真实的写越权后果），
     * 但它和 {@code /save} 是同一个 DTO、同一个前端写法，
     * 一旦将来实现改成"按 userId 取简历"就会立刻变成越权口子。
     *
     * <p><b>改法</b>：与 T54/C-5 对 {@code /save} 的处理完全一致 ——
     * 必须登录，且 {@code userId} 一律以 token 为准、<b>请求体里的值直接覆盖掉</b>。
     *
     * <p><b>会不会打断演示</b>：不会。前端只有 {@code api/match.js} 里
     * {@code calculateMatch(resumeId, jobId)} 这个定义，<b>没有任何页面调用它</b>；
     * 真正的演示链路走的是 {@code /recommend}。
     */
    @PostMapping("/calculate")
    public Result<MatchResponse> calculateMatch(@RequestBody MatchRequest request,
                                                @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                                String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
        }
        request.setUserId(currentUserId);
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
     *
     * <p><b>T56/#5</b>：与 {@code /calculate} 同一处理 —— 必须登录，
     * {@code userId} 以 token 为准并覆盖请求体。改前它同样不读 Authorization，
     * 请求体里的 {@code userId} 形同虚设（service 只读 resumeId）。
     */
    @PostMapping("/recommend")
    public Result<List<RecommendItem>> recommend(@RequestBody RecommendRequest request,
                                                 @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                                 String authorization) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
        }
        request.setUserId(currentUserId);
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

    /**
     * 以下解析逻辑 T56 起统一转调 {@link TokenAuth}，本类不再自己拼
     * {@code "Bearer "} 前缀和 role 字符串比较 —— 全项目只有那一份实现。
     * 保留私有方法只为不改动既有调用点签名，方法体已是纯转调。
     */
    private String resolveRole(String authorization) {
        return TokenAuth.role(authorization);
    }

    /** token 里的 role 是否为管理员，判定与 {@link TokenAuth#isAdmin} 同源。 */
    private boolean resolveIsAdmin(String authorization) {
        return TokenAuth.isAdmin(authorization);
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
     * 需要"必须登录"的端点请自行判 null 后返回 401。
     */
    private Long resolveUserId(String authorization) {
        return TokenAuth.userId(authorization);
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

    /**
     * 切换"收藏"（T56/#4）。
     *
     * <p><b>改前的状态</b>：不读 Authorization，任何人拼一个自增 matchId 就能把
     * <b>别人</b>的匹配记录反复收藏/取消收藏 —— 改的是别人的数据（写越权），
     * 虽然不泄露隐私，但会让对方历史里的收藏状态被远程拨动。
     *
     * <p><b>改法</b>：与 {@code GET /api/match/{matchId}}（T54/C-4）同一口径 ——
     * 无 token → 401；记录不存在 → 900（MATCH_NOT_FOUND）；非本人且非管理员 → 403。
     *
     * <p><b>会不会打断演示</b>：不会。全仓搜过，前端只有 {@code api/match.js} 里
     * {@code toggleFavorite} 的定义，<b>没有页面调用</b>，也没有 Feign 调用方。
     */
    @PutMapping("/favorite/{matchId}")
    public Result<Void> toggleFavorite(@PathVariable Long matchId,
                                       @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                       String authorization) {
        return toggleFlag(matchId, authorization, true);
    }

    /**
     * 切换"忽略"（T56/#4）。与 {@link #toggleFavorite} 同口径，只是改的字段不同。
     */
    @PutMapping("/ignore/{matchId}")
    public Result<Void> toggleIgnore(@PathVariable Long matchId,
                                     @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                     String authorization) {
        return toggleFlag(matchId, authorization, false);
    }

    /**
     * 收藏 / 忽略两个切换端点的公共体：先认证、再查记录、再判归属，最后才改。
     *
     * <p>两个端点的判定完全一样，只有"改哪个字段"不同，所以把判定收在一处，
     * 避免将来给收藏补了一条规则、却忘了给忽略补 —— 那正是本次要防的"两处逻辑漂移"。
     *
     * @param favorite true 走 {@code toggleFavorite}，false 走 {@code toggleIgnore}
     */
    private Result<Void> toggleFlag(Long matchId, String authorization, boolean favorite) {
        Long currentUserId = resolveUserId(authorization);
        if (currentUserId == null) {
            return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
        }
        MatchRecord record = matchService.getMatchDetail(matchId);
        if (record == null) {
            return Result.error(ResultCode.MATCH_NOT_FOUND.getCode(), ResultCode.MATCH_NOT_FOUND.getMessage());
        }
        if (!currentUserId.equals(record.getUserId()) && !resolveIsAdmin(authorization)) {
            log.warn("越权切换匹配标记被拒绝：matchId={}, 操作={}, ownerUserId={}, 请求方 userId={}",
                    matchId, favorite ? "favorite" : "ignore", record.getUserId(), currentUserId);
            return Result.error(ResultCode.FORBIDDEN.getCode(), ResultCode.FORBIDDEN.getMessage());
        }
        if (favorite) {
            matchService.toggleFavorite(matchId);
        } else {
            matchService.toggleIgnore(matchId);
        }
        return Result.success(null);
    }
}
