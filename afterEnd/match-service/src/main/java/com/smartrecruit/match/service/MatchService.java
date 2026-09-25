package com.smartrecruit.match.service;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.match.dto.MatchExplainRequest;
import com.smartrecruit.match.dto.MatchExplainResponse;
import com.smartrecruit.match.dto.MatchRequest;
import com.smartrecruit.match.dto.MatchResponse;
import com.smartrecruit.match.dto.RecommendDetailResponse;
import com.smartrecruit.match.dto.RecommendItem;
import com.smartrecruit.match.dto.RecommendRequest;
import com.smartrecruit.match.entity.MatchRecord;
import com.smartrecruit.match.feign.dto.ResumeDTO;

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
     * 读一份简历，并把「下游怎么答的」<b>原样</b>交回调用方（T62）。
     *
     * <p><b>为什么返回 {@code Result} 而不是 {@code ResumeDTO} / {@code null}</b>：
     * 401（无 token）/ 403（非本人）/ 500（不存在）必须能被调用方区分开，
     * 压成 null 就再也分不开了 —— 那正是 T62 的根因
     * （见 {@code MatchController#resumeDenial} 的说明与下游实测合同表）。
     *
     * <p>只有"必须登录"的两个端点用它。{@code /calculate} 与 {@code /recommend}
     * 仍走旧的 {@code getResume()}（吞掉 code、失败即 null ⇒ 上层一律 500），
     * <b>本单未改它们</b>，属已知的同根因遗留项。
     *
     * @return 下游的原始应答；{@code null} 表示<b>调用没打通</b>
     *         （超时 / 服务不可用 / 响应体解析失败）—— 那是基础设施故障，不是业务拒绝
     */
    Result<ResumeDTO> loadResume(Long resumeId);

    /**
     * 单条推荐详情：匹配结果 + 岗位详情 + 简历摘要，供 MatchDetail.vue 一页读完。
     *
     * <p><b>T62：简历由调用方取好再传进来</b>（{@code ResumeDTO}）。本方法<b>不再</b>
     * 自己取简历 —— 因为"能不能看这份简历"的判定必须发生在那一次 Feign 调用上，
     * 而取简历的下游业务码只有调用方能看到（见 {@link #loadResume}）。
     * 传进来的简历必须已经过可见性判定。
     *
     * @param resume 已判定可见的简历（非 null）
     * @param jobId  岗位 ID
     */
    RecommendDetailResponse getRecommendDetail(ResumeDTO resume, Long jobId);

    /**
     * AI 增强解读（T16/P2）：在规则匹配之上，生成"匹配理由 / 面试准备建议 / 简历改进建议"三段文案。
     *
     * <p><b>AI 那一半永不抛异常、永不白屏</b>（T46）：没填 Key 且免费额度用完时返回
     * {@code aiAvailable=false} + 原因，同时把规则匹配结论一并带上（需求书 5.3 第 4 条）。
     *
     * <p><b>T62：本方法不再接收 userId</b>。改前那个 {@code userId} 参数只被一条
     * "没有身份就降级"的分支使用，而那条分支是<b>死代码</b>（见 {@code MatchController#resolveUserId}），
     * 已随该分支一起删除；身份一律由调用方在进入本方法之前判完（未登录直接 401）。
     *
     * @param authorization 调用方透传的 Authorization 头，用于在 user-service 侧确定
     *                      "用谁的 Key、扣谁的免费额度"
     * @param resume        已判定可见的简历（非 null）
     * @param request       请求体（resumeId 由调用方校验过，jobId 在本方法内校验）
     */
    MatchExplainResponse explain(String authorization, ResumeDTO resume, MatchExplainRequest request);

    List<MatchRecord> getUserMatches(Long userId);

    MatchRecord getMatchDetail(Long matchId);

    void toggleFavorite(Long matchId);

    void toggleIgnore(Long matchId);
}
