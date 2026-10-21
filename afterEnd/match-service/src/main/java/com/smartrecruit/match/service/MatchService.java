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
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.ResumeDTO;

import java.util.List;

public interface MatchService {

    /**
     * 单次匹配计算（不落库）。
     *
     * <p><b>T67：简历由调用方取好并判过可见性再传进来</b> —— 与
     * {@link #getRecommendDetail}、{@link #explain} 完全同一契约。改前本方法自己
     * {@code getResume(resumeId)}，而那个方法把下游业务码丢掉了，于是
     * 「未登录 / 非本人 / 简历不存在」全被压成 {@code code 500 简历不存在}；
     * 现在"读简历 + 判四态"这一步上移到 {@code MatchController}（只有它看得到下游 code）。
     *
     * @param resume 已判定可见的简历（非 null）
     */
    MatchResponse calculateMatch(MatchRequest request, ResumeDTO resume);

    MatchResponse saveOrUpdateMatch(MatchRequest request);

    /**
     * 批量推荐：用一份简历对全部在招岗位逐条打分，按分数倒序返回。
     *
     * <p>只算不存——需要落库时前端会另调 {@code /api/match/save}。
     *
     * <p><b>T67：与 {@link #calculateMatch} 同一处理</b> —— 简历由调用方判过可见性
     * 再传进来，本方法不再自己读简历（同根因，与 T62 修的两个端点收敛到同一条通道）。
     *
     * @param resume 已判定可见的简历（非 null）
     */
    List<RecommendItem> recommend(RecommendRequest request, ResumeDTO resume);

    /**
     * 推荐核心计算（不含缓存读写），供 {@link #recommend} 与预热监听器共用。
     *
     * <p>与线上 {@link #recommend} 逐字节一致：召回 → 重排 → 排序 → 截断 全部复用同一套逻辑，
     * 区别只在"岗位从哪来"——recommend 走 Feign 拉全量在招岗位，
     * 预热线程无 token 走直查库（见 MatchWarmupListener）。两者岗位池都是 {@code status=1}，
     * 输入相同则输出相同，因此预热写出的缓存键能被真实请求直接命中。
     *
     * @param resume         已判定可见的简历（非 null）
     * @param jobs           在招岗位全集（调用方按各自口径取好）
     * @param limit          返回条数上限（全局截断用）
     * @param perSourceLimit 分源限额；0/负数表示不分源
     */
    List<RecommendItem> doRecommend(ResumeDTO resume, List<JobDetailDTO> jobs, int limit, int perSourceLimit);

    /**
     * 读一份简历，并把「下游怎么答的」<b>原样</b>交回调用方（T62）。
     *
     * <p><b>为什么返回 {@code Result} 而不是 {@code ResumeDTO} / {@code null}</b>：
     * 401（无 token）/ 403（非本人）/ 500（不存在）必须能被调用方区分开，
     * 压成 null 就再也分不开了 —— 那正是 T62 的根因
     * （见 {@code MatchController#resumeDenial} 的说明与下游实测合同表）。
     *
     * <p><b>T67 起：本类全部四个"要读简历"的端点都统一走它</b>
     * （{@code /calculate}、{@code /recommend}、{@code /explain}、
     * {@code GET /recommend/{resumeId}/{jobId}}）—— 类里不再有第二份"吞掉 code"的实现。
     * {@code /save} 也改成经由它读取，但保持原先"读不到即 500"的对外语义（不在三态矩阵内）。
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
