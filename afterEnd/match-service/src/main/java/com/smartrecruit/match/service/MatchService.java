package com.smartrecruit.match.service;

import com.smartrecruit.match.dto.MatchExplainRequest;
import com.smartrecruit.match.dto.MatchExplainResponse;
import com.smartrecruit.match.dto.MatchRequest;
import com.smartrecruit.match.dto.MatchResponse;
import com.smartrecruit.match.dto.RecommendDetailResponse;
import com.smartrecruit.match.dto.RecommendItem;
import com.smartrecruit.match.dto.RecommendRequest;
import com.smartrecruit.match.entity.MatchRecord;

import java.util.List;

public interface MatchService {

    MatchResponse calculateMatch(MatchRequest request);

    MatchResponse saveOrUpdateMatch(MatchRequest request);

    /**
     * 批量推荐：用一份简历对全部在招岗位逐条打分，按分数倒序返回。
     *
     * <p>只算不存——需要落库时前端会另调 {@code /api/match/save}。
     */
    List<RecommendItem> recommend(RecommendRequest request);

    /**
     * 单条推荐详情：匹配结果 + 岗位详情 + 简历摘要，供 MatchDetail.vue 一页读完。
     */
    RecommendDetailResponse getRecommendDetail(Long resumeId, Long jobId);

    /**
     * AI 增强解读（T16/P2）：在规则匹配之上，生成"匹配理由 / 面试准备建议 / 简历改进建议"三段文案。
     *
     * <p><b>永不抛异常、永不白屏</b>：没填 Key 且免费额度用完时返回
     * {@code aiAvailable=false} + 原因，同时把规则匹配结论一并带上（需求书 5.3 第 4 条）。
     *
     * @param authorization 调用方透传的 Authorization 头，用于在 user-service 侧确定 userId
     * @param userId        从 Authorization 解析出的用户 ID；为 null 表示未登录
     */
    MatchExplainResponse explain(String authorization, Long userId, MatchExplainRequest request);

    List<MatchRecord> getUserMatches(Long userId);

    MatchRecord getMatchDetail(Long matchId);

    void toggleFavorite(Long matchId);

    void toggleIgnore(Long matchId);
}
