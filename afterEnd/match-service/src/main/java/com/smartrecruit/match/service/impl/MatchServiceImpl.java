package com.smartrecruit.match.service.impl;

import com.alibaba.fastjson.JSON;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.match.cache.RecommendCacheService;
import com.smartrecruit.match.dto.MatchExplainRequest;
import com.smartrecruit.match.dto.MatchExplainResponse;
import com.smartrecruit.match.dto.MatchRequest;
import com.smartrecruit.match.dto.MatchResponse;
import com.smartrecruit.match.dto.RecommendDetailResponse;
import com.smartrecruit.match.dto.RecommendItem;
import com.smartrecruit.match.dto.RecommendRequest;
import com.smartrecruit.match.entity.MatchRecord;
import com.smartrecruit.match.feign.JobFeignClient;
import com.smartrecruit.match.feign.ResumeFeignClient;
import com.smartrecruit.match.feign.UserAiFeignClient;
import com.smartrecruit.match.feign.dto.AiChatRequestDTO;
import com.smartrecruit.match.feign.dto.AiChatResponseDTO;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.JobPageDTO;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.mapper.MatchRecordMapper;
import com.smartrecruit.match.scoring.MatchScoringEngine;
import com.smartrecruit.match.scoring.SalaryGapAnalyzer;
import com.smartrecruit.match.scoring.ScoringDataLoader;
import com.smartrecruit.match.scoring.SkillRelationGraph;
import com.smartrecruit.match.recall.RecallCandidateSelector;
import com.smartrecruit.match.scoring.model.JobProfile;
import com.smartrecruit.match.scoring.model.JobSkillRef;
import com.smartrecruit.match.scoring.model.MatchScoreResult;
import com.smartrecruit.match.scoring.model.ResumeProfile;
import com.smartrecruit.match.service.MatchService;
import com.smartrecruit.match.service.ai.MatchExplainAssistant;
import com.smartrecruit.match.service.rule.RuleAdviceGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class MatchServiceImpl implements MatchService {

    /** T92：推荐结果缓存（Redis 不可用时自动跳过，见 RecommendCacheService 的说明）。 */
    private final RecommendCacheService recommendCache;

    /** 批量推荐默认返回条数。前端不传 limit 时用它，避免一次性把整库岗位怼给页面。 */
    private static final int DEFAULT_RECOMMEND_LIMIT = 20;

    /**
     * 单次拉取在招岗位的页大小。
     *
     * <p>当前库里在招岗位 43 条，一次取完足够；留到 500 是给数据增长留余量。
     * 若 total 超过它，日志会告警——宁可日志吵，也不要静默少推荐几个岗位。
     */
    private static final int ON_SALE_PAGE_SIZE = 500;

    /** T87 召回下限倍数：候选数 < max(limit, 默认) × 该值 时回退全量打分（判据 C4）。 */
    private static final int RECALL_FLOOR_MULTIPLIER = 3;

    /** 无法使用 AI 时的通道标识，与 user-service 的 AiChannel.NONE 对齐。 */
    private static final String CHANNEL_NONE = "none";

    private final MatchRecordMapper matchRecordMapper;
    private final ResumeFeignClient resumeFeignClient;
    private final JobFeignClient jobFeignClient;
    private final ScoringDataLoader scoringDataLoader;
    private final UserAiFeignClient userAiFeignClient;
    private final MatchExplainAssistant matchExplainAssistant;
    /** T46：AI 不出文案时的规则内核。它不联网、不消耗额度、不会失败。 */
    private final RuleAdviceGenerator ruleAdviceGenerator;
    /** T87：两段式召回层（纯布尔预筛，不调用打分引擎）。 */
    private final RecallCandidateSelector recallCandidateSelector;

    /**
     * 单次匹配计算（不落库）。
     *
     * <p><b>T67</b>：改前这里是 {@code getResume(request.getResumeId())} 自己读简历，
     * 那个方法把下游业务码丢掉了 ⇒ 「未登录 / 非本人 / 不存在」一律 500。
     * 现在简历由 {@code MatchController} 取好、判过可见性（401/403/404）再传进来，
     * 与 {@link #getRecommendDetail}、{@link #explain} 完全同构。
     *
     * @param resume 已判定可见的简历（非 null）
     */
    @Override
    public MatchResponse calculateMatch(MatchRequest request, ResumeDTO resume) {
        // 契约防御：调用方必须先过 MatchController#resumeDenial。
        // 真走到这里说明有人绕过了那道闸门，宁可明确报错，也不要拿 null 去打分。
        if (resume == null) {
            throw new IllegalArgumentException("简历不能为空");
        }

        // 获取职位信息
        JobDetailDTO job = getJob(request.getJobId());
        if (job == null) {
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }

        // T16/P1：五维可解释匹配（技能40/城市20/薪资20/经验10/学历10）。
        MatchScoreResult scored = scoreOne(resume, job);

        MatchResponse response = new MatchResponse();
        response.setMatchScore(scored.getTotal());
        // 铁律 A：对外必须同时给五档，所以档位要提到顶层，不能只埋在 scoreDetail 的 JSON 里。
        response.setBand(scored.getBand());
        response.setBandLabel(scored.getBandLabel());
        response.setScoreDetail(JSON.toJSONString(scored));

        return response;
    }

    @Override
    public MatchResponse saveOrUpdateMatch(MatchRequest request) {
        // T67：读简历的通道收敛到 loadResume 一处（本类不再有第二份"吞 code"的实现）。
        // 但本方法只被 /save 调用，而 /save 不在本单的三态矩阵里 —— 所以这里用
        // requireResume 保持它改动前"读不到简历 ⇒ code 500 简历不存在"的对外语义，
        // 不借《修 bug》之名顺手改掉一个未被点名的端点契约。
        ResumeDTO resume = requireResume(request.getResumeId());

        MatchResponse calcResult = calculateMatch(request, resume);
        MatchRecord existRecord = matchRecordMapper.selectByUserResumeAndJob(
                request.getUserId(), request.getResumeId(), request.getJobId());
        if (existRecord != null) {
            return updateSavedMatch(existRecord, calcResult);
        }

        MatchRecord record = new MatchRecord();
        record.setUserId(request.getUserId());
        record.setResumeId(request.getResumeId());
        record.setJobId(request.getJobId());
        record.setMatchScore(calcResult.getMatchScore());
        record.setScoreDetail(calcResult.getScoreDetail());
        record.setIsFavorite(0);
        record.setIsIgnored(0);
        try {
            matchRecordMapper.insert(record);
        } catch (DuplicateKeyException e) {
            MatchRecord concurrent = matchRecordMapper.selectByUserResumeAndJob(
                    request.getUserId(), request.getResumeId(), request.getJobId());
            if (concurrent == null) {
                throw e;
            }
            return updateSavedMatch(concurrent, calcResult);
        }

        return convertToResponse(record);
    }

    private MatchResponse updateSavedMatch(MatchRecord record, MatchResponse score) {
        record.setMatchScore(score.getMatchScore());
        record.setScoreDetail(score.getScoreDetail());
        matchRecordMapper.updateScore(record.getId(), record.getMatchScore(), record.getScoreDetail());
        return convertToResponse(record);
    }

    /**
     * 批量推荐。
     *
     * <p><b>T67</b>：与 {@link #calculateMatch(MatchRequest, ResumeDTO)} 同一处理 ——
     * 简历由 {@code MatchController} 判过可见性再传进来，本方法不再自己读。
     * 改前那句 {@code getResume(request.getResumeId())} 同样是"吞掉 code"的通道，
     * 会让非本人拿到 code 500 而不是 403。
     *
     * @param resume 已判定可见的简历（非 null）
     */
    @Override
    public List<RecommendItem> recommend(RecommendRequest request, ResumeDTO resume) {
        if (request == null) {
            throw new IllegalArgumentException("请求不能为空");
        }
        if (resume == null) {
            throw new IllegalArgumentException("简历不能为空");
        }

        BigDecimal minScore = request.getMinScore() == null ? BigDecimal.ZERO : request.getMinScore();
        int limit = (request.getLimit() == null || request.getLimit() <= 0)
                ? DEFAULT_RECOMMEND_LIMIT
                : request.getLimit();
        int perSourceLimit = request.getPerSourceLimit() == null ? 0 : request.getPerSourceLimit();

        // ---- T92：推荐结果缓存 ----
        // 只有"纯默认口径"才缓存：带 minScore 的调用（评测/调试）结果受阈值影响，
        // 而工单规定的 key 里没有这一维。宁可这类调用不缓存，也不能让它们读到
        // 用一个阈值算出来、被另一个阈值复用的结果。
        // poolVersion 为 null 表示 Redis 不可用 —— 同样直接跳过缓存，不拖累主流程。
        String poolVersion = (minScore.compareTo(BigDecimal.ZERO) > 0) ? null : recommendCache.poolVersion();
        String cacheKey = poolVersion == null
                ? null
                : recommendCache.buildKey(resume.getId(), poolVersion, limit, perSourceLimit);
        if (cacheKey != null) {
            List<RecommendItem> cached = recommendCache.get(cacheKey);
            if (cached != null) {
                log.info("推荐命中缓存：key={}, {} 条", cacheKey, cached.size());
                return cached;
            }
        }

        List<JobDetailDTO> jobs = listOnSaleJobs();
        List<RecommendItem> result = doRecommend(resume, jobs, limit, perSourceLimit);

        // T92：写缓存（仅默认口径 minScore=0 时 cacheKey 非 null）。
        if (cacheKey != null) {
            recommendCache.set(cacheKey, result);
        }
        return result;
    }

    /**
     * 推荐核心计算（不含缓存读写），供 {@link #recommend} 与预热监听器共用。
     *
     * <p><b>与线上口径逐字节一致</b>：召回 → 重排 → 排序 → 截断 全部复用同一套逻辑，
     * 区别只是"岗位从哪来"——recommend 走 Feign 拉全量在招岗位，
     * 预热线程无 token 走直查库（见 MatchWarmupListener）。两者岗位池都是 {@code status=1}，
     * 输入相同则输出相同，因此预热写出的缓存键能被真实请求直接命中。</p>
     *
     * <p><b>minScore 固定为 0</b>：缓存只服务于默认口径（见 {@link #recommend} 的 cacheKey 约束），
     * 带阈值的评测调用不会依赖这条缓存，故这里不需要阈值参数。</p>
     *
     * @param resume         已判定可见的简历（非 null）
     * @param jobs           在招岗位全集（已按调用方口径取好）
     * @param limit          返回条数上限（全局截断用）
     * @param perSourceLimit 分源限额；0/负数表示不分源
     */
    @Override
    public List<RecommendItem> doRecommend(ResumeDTO resume, List<JobDetailDTO> jobs, int limit, int perSourceLimit) {
        if (resume == null || jobs == null || jobs.isEmpty()) {
            return Collections.emptyList();
        }

        // 关系图与全库岗位技能只载入一次：43 个岗位逐个查会退化成 N+1，
        // 而关系图每次重建的成本远高于"复用同一份"。
        SkillRelationGraph graph = scoringDataLoader.loadRelationGraph();
        Map<Long, List<JobSkillRef>> jobSkillsByJob = scoringDataLoader.loadJobSkillsByJob();
        ResumeProfile resumeProfile = scoringDataLoader.loadResumeProfile(resume);

        // ---- T87 两段式：召回（廉价布尔预筛）→ 重排（现有五维 + 技能关系图） ----
        // 召回层只做布尔判定，绝不调用 MatchScoringEngine.score（避免变相单段，判据 C1）。
        // 高召回、低精度：仅当"技能零交叠 且 城市不匹配"同时成立才丢弃，
        // 保证盲标 ground truth 里的"应推"岗位不会被召回漏掉（判据 C2）。
        int recallFloor = Math.max(limit, DEFAULT_RECOMMEND_LIMIT) * RECALL_FLOOR_MULTIPLIER;
        List<JobDetailDTO> candidateJobs = new ArrayList<>(jobs.size());
        Map<Long, JobProfile> candidateProfileById = new LinkedHashMap<>();
        for (JobDetailDTO job : jobs) {
            JobProfile jobProfile = scoringDataLoader.buildJobProfile(job, jobSkillsByJob);
            if (recallCandidateSelector.isCandidate(resumeProfile, jobProfile)) {
                candidateJobs.add(job);
                candidateProfileById.put(job.getId(), jobProfile);
            }
        }
        // 判据 C4：召回候选不足下限时回退全量打分，保证重排"有得选"。
        if (candidateJobs.size() < recallFloor) {
            log.warn("T87 召回候选 {} 条 < 下限 {}，回退全量 {} 条打分（避免重排无候选可排）",
                    candidateJobs.size(), recallFloor, jobs.size());
            candidateJobs = jobs;
            candidateProfileById.clear();
        }

        List<RecommendItem> items = new ArrayList<>(candidateJobs.size());
        for (JobDetailDTO job : candidateJobs) {
            JobProfile jobProfile = candidateProfileById.get(job.getId());
            if (jobProfile == null) {
                jobProfile = scoringDataLoader.buildJobProfile(job, jobSkillsByJob);
            }
            // 重排：逐条复用同一套打分逻辑，保证"批量推荐"和"单次匹配 /api/match/calculate"
            // 两条路径对同一对简历-岗位给出的分数完全一致。
            MatchScoreResult scored = MatchScoringEngine.score(resumeProfile, jobProfile, graph);
            items.add(buildRecommendItem(job, scored));
        }

        // 分数相同时按 jobId 升序兜底：否则同一批数据在不同次调用里可能因为
        // 排序稳定性依赖底层集合顺序而出现顺序抖动，违背"可复现"要求。
        items.sort(Comparator.comparing(RecommendItem::getMatchScore).reversed()
                .thenComparing(RecommendItem::getJobId));

        // ---- T90：分源限额。默认（0）走全局截断，行为与改前逐字节一致；
        //      评测口径（RecallEvaluator.productionTopK 不设该字段）只会落进默认分支。 ----
        if (perSourceLimit > 0) {
            return limitBySource(items, perSourceLimit);
        }
        return items.size() > limit ? new ArrayList<>(items.subList(0, limit)) : items;
    }

    /**
     * T90：按来源平台各取前 N 条后合并（组内即全局分数序 —— 入参已按分数降序排好，
     * 分组时保持遍历顺序，每组取前 N 个自然就是该源的分数头部）。
     *
     * <p>合并结果再整体按分数排一次：分组-拼接的过程不保证跨源有序，
     * 而「全部」视图要的是合并后的全局分数序（前端在那之上自己取前 20）。
     * 某个源库存不足 N 条时有多少给多少，不凑数、不重复（工单验收口径）。
     *
     * <p>source 为 null（历史数据没写来源）归入空串组一并限额，不会绕过闸门。
     * 这里**不套全局 limit**：套了会把弱势来源重新挤掉，分源限额就白做了；
     * 返回条数上界 = 来源数 × N，量级与原 20 同阶，不存在放大风险。
     */
    private List<RecommendItem> limitBySource(List<RecommendItem> sortedItems, int perSourceLimit) {
        Map<String, List<RecommendItem>> bySource = new LinkedHashMap<>();
        for (RecommendItem item : sortedItems) {
            String source = item.getSource() == null ? "" : item.getSource();
            bySource.computeIfAbsent(source, k -> new ArrayList<>()).add(item);
        }

        List<RecommendItem> merged = new ArrayList<>(Math.min(sortedItems.size(), bySource.size() * perSourceLimit));
        for (List<RecommendItem> group : bySource.values()) {
            merged.addAll(group.size() > perSourceLimit ? group.subList(0, perSourceLimit) : group);
        }

        merged.sort(Comparator.comparing(RecommendItem::getMatchScore).reversed()
                .thenComparing(RecommendItem::getJobId));
        return merged;
    }

    /**
     * 单条推荐详情（T62：简历由调用方取好并判过可见性再传进来）。
     *
     * <p>改前这里自己 {@code getResume(resumeId)}，而那个方法把下游业务码丢掉了，
     * 于是"无权"和"不存在"都变成 null ⇒ 一律 500"简历不存在"。
     * 现在这一步上移给 Controller 做（它才拿得到下游业务码），这里只负责算分与装配。
     *
     * @param resume 已判定可见的简历（非 null）
     */
    @Override
    public RecommendDetailResponse getRecommendDetail(ResumeDTO resume, Long jobId) {
        // 契约防御：本方法的调用方必须先过 MatchController#resumeDenial。
        // 真走到这里说明有人绕过了那道闸门，宁可明确报错，也不要拿 null 去打分。
        if (resume == null) {
            throw new IllegalArgumentException("简历不能为空");
        }

        JobDetailDTO job = getJob(jobId);
        if (job == null) {
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }

        Scored scored = scoreWithProfiles(resume, job);
        MatchScoreResult result = scored.result;

        RecommendDetailResponse response = new RecommendDetailResponse();
        response.setMatchScore(result.getTotal());
        response.setBand(result.getBand());
        response.setBandLabel(result.getBandLabel());
        response.setScoreDetail(JSON.toJSONString(result));

        // T60/E5：薪资差距。它是纯规则结论，跟着详情页一起回，
        // 页面一进来就能看到，不需要（也不应该）先点一次 AI 解读。
        response.setSalaryGap(SalaryGapAnalyzer.analyze(scored.resumeProfile, scored.jobProfile));

        response.setJobId(job.getId());
        response.setSource(job.getSource());
        // T72 §6：把官网原始链接带到匹配详情页，供「去官网投递」使用。
        // 数据链路：job_service.source_url → job-service /api/job/detail/{id} →
        //          JobDetailDTO.sourceUrl → 这里 → 前端 MatchDetail.vue。
        // 中间任何一环少声明这个字段，Jackson 都会静默丢弃（不报错），
        // 表现就是"接口通了、按钮没了" —— 所以两端 DTO 的字段名必须逐字对齐。
        response.setSourceUrl(job.getSourceUrl());
        response.setTitle(job.getTitle());
        response.setCompanyName(job.getCompanyName());
        response.setCity(job.getCity());
        response.setSalaryRange(job.getSalaryRange());
        response.setExperienceRequired(job.getExperienceRequired());
        response.setEducationRequired(job.getEducationRequired());
        response.setWelfare(job.getWelfare());
        response.setDescription(job.getDescription());
        response.setSkills(job.getSkills());

        response.setResumeId(resume.getId());
        response.setResumeName(resume.getFullName());
        response.setExpectedCity(resume.getExpectedCity());
        response.setExpectedSalary(resume.getExpectedSalary());

        return response;
    }

    /**
     * AI 增强解读（T16/P2）。
     *
     * <p>执行顺序刻意是"先算规则、再谈 AI"：
     * 规则那一半无论如何都要算出来并返回，AI 只是锦上添花。
     * 这样即使 user-service 全挂、用户没填 Key、免费额度用尽，
     * 这个接口依然是一个<b>有效响应</b>，而不是一个错误。
     *
     * <p><b>T62：本方法只负责"算 + 调 AI"，不再负责任何身份判定。</b>
     * 必须登录（无 token 401）与归属（非本人且非管理员 403）都由
     * {@code MatchController} 在进入本方法之前判完，签名里因此也没有了
     * {@code userId} 参数 —— 它原来只服务于一条<b>死掉的降级分支</b>：
     *
     * <pre>
     * // 改前（已删除）：
     * Long effectiveUserId = userId != null ? userId : request.getUserId();
     * if (effectiveUserId == null) { ...未登录优雅降级... }
     * </pre>
     *
     * <p>那段注释写的是"未登录时应该拿到一条温和的降级提示，而不是一个 401"，
     * 但<b>它从来没被执行过</b>：改前的 {@code getResume(request.getResumeId())}
     * （那个吞 code 的方法 T67 已删除）在未登录（下游 401 → data 为 null）时就已经先抛了
     * {@code RESUME_NOT_FOUND}，而有 token 时 {@code userId != null} 又进不去这个分支
     * ⇒ <b>无 token / 有 token 两条路都到不了它，是死代码</b>。
     *
     * <p><b>必须保留的降级只有一种</b>：AI 不可用（没 Key / 额度用完 / 通道挂了）时，
     * {@link RuleAdviceGenerator} 的规则内核照常把三段文案填上（T46 的核心，本次未动）。
     *
     * @param authorization 透传给 user-service，决定"用谁的 Key、扣谁的额度"
     * @param resume        已判定可见的简历（非 null）
     * @param request       请求体
     */
    @Override
    public MatchExplainResponse explain(String authorization, ResumeDTO resume, MatchExplainRequest request) {
        long start = System.currentTimeMillis();

        if (request == null || request.getJobId() == null) {
            throw new IllegalArgumentException("jobId 不能为空");
        }
        if (resume == null) {
            // 同 getRecommendDetail：本方法的契约是"简历已判过可见性"。
            throw new IllegalArgumentException("简历不能为空");
        }

        JobDetailDTO job = getJob(request.getJobId());
        if (job == null) {
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }

        Scored scored = scoreWithProfiles(resume, job);
        MatchScoreResult result = scored.result;

        MatchExplainResponse response = new MatchExplainResponse();
        response.setMatchScore(result.getTotal());
        response.setBand(result.getBand());
        response.setBandLabel(result.getBandLabel());
        response.setGaps(result.getGaps());
        response.setGapNotes(result.getGapNotes());
        response.setHighlights(result.getHighlights());

        // T60/E5：薪资差距的结构化结论。与 /recommend/{resumeId}/{jobId} 那份
        // 出自同一个 SalaryGapAnalyzer，不会两处各算一套。
        response.setSalaryGap(SalaryGapAnalyzer.analyze(scored.resumeProfile, scored.jobProfile));

        // T46：上移到 AI 分支之前 —— 规则内核在"AI 挂了 / 额度用完"这些降级路径上
        // 都要用，不能只给"能调 AI"的那一路准备好。
        // 复用打分时已经装配好的画像，不再重复查一遍库。
        // （T62 修正：原注释还列了一项"没有身份"，那条路径已随死分支删除 ——
        //   未登录根本进不到本方法，Controller 直接 401。）
        ResumeProfile profile = scored.resumeProfile;

        AiChatRequestDTO chatRequest = new AiChatRequestDTO();
        chatRequest.setSystemPrompt(matchExplainAssistant.systemPrompt(result.isPromptInjectionDetected()));
        chatRequest.setUserPrompt(matchExplainAssistant.userPrompt(resume, profile, job, result));
        chatRequest.setMaxTokens(MatchExplainAssistant.EXPLAIN_MAX_TOKENS);

        try {
            Result<AiChatResponseDTO> feignResult = userAiFeignClient.chat(authorization, chatRequest);
            AiChatResponseDTO data = feignResult == null ? null : feignResult.getData();

            if (data == null) {
                response.setAiAvailable(false);
                response.setSource(CHANNEL_NONE);
                response.setReason(feignResult == null
                        ? "AI 服务没有返回内容，规则匹配结果不受影响"
                        : "AI 服务返回异常：" + feignResult.getMessage());
                ruleAdviceGenerator.fillInto(result, profile, job, response);
            } else {
                response.setAiAvailable(data.isAiAvailable());
                response.setUsedFreeTrial(data.isUsedFreeTrial());
                response.setSource(data.getSource() == null ? CHANNEL_NONE : data.getSource());
                response.setReason(data.getReason());
                response.setModel(data.getModel());
                response.setHttpStatus(data.getHttpStatus());
                if (data.isOk()) {
                    matchExplainAssistant.parseInto(data.getContent(), response);
                }
                if (hasAdviceText(response)) {
                    // 模型真的给出了内容：标成 ai，一个字都不用规则内容去覆盖或拼接。
                    response.setAdviceSource(RuleAdviceGenerator.SOURCE_AI);
                } else {
                    // 通道通不通是一回事，页面有没有内容是另一回事：
                    // 模型没给（不可用 / 超时 / 返回了解析不了的 JSON），就用规则内核兜底，
                    // 这样"没 Key 也能演示"这条设计要求才真正成立。
                    ruleAdviceGenerator.fillInto(result, profile, job, response);
                }
            }
        } catch (Exception e) {
            // 服务间调用失败（超时/503/Nacos 抖动）绝不能让整个接口 500：
            // 降级成"没有 AI 文案"，规则结果照常返回。
            log.warn("调用 user-service 的 AI 转发接口失败，本次降级为无 AI 文案: resumeId={}, jobId={}",
                    request.getResumeId(), request.getJobId(), e);
            response.setAiAvailable(false);
            response.setSource(CHANNEL_NONE);
            response.setReason("AI 服务暂时不可用（" + e.getClass().getSimpleName()
                    + "），规则匹配结果不受影响，可稍后重试");
            ruleAdviceGenerator.fillInto(result, profile, job, response);
        }

        response.setElapsedMs(System.currentTimeMillis() - start);
        return response;
    }

    /** 三段文案里是否<b>至少有一段</b>真的有内容（判断要不要用规则内核兜底）。 */
    private static boolean hasAdviceText(MatchExplainResponse response) {
        return response.getMatchReason() != null && !response.getMatchReason().isBlank()
                || response.getInterviewTips() != null && !response.getInterviewTips().isEmpty()
                || response.getResumeAdvice() != null && !response.getResumeAdvice().isEmpty();
    }

    @Override
    public List<MatchRecord> getUserMatches(Long userId) {
        return matchRecordMapper.selectByUserId(userId);
    }

    @Override
    public MatchRecord getMatchDetail(Long matchId) {
        return matchRecordMapper.selectById(matchId);
    }

    @Override
    public void toggleFavorite(Long matchId) {
        MatchRecord record = matchRecordMapper.selectById(matchId);
        if (record != null) {
            record.setIsFavorite(record.getIsFavorite() == 1 ? 0 : 1);
            matchRecordMapper.updateById(record);
        }
    }

    @Override
    public void toggleIgnore(Long matchId) {
        MatchRecord record = matchRecordMapper.selectById(matchId);
        if (record != null) {
            record.setIsIgnored(record.getIsIgnored() == 1 ? 0 : 1);
            matchRecordMapper.updateById(record);
        }
    }

    /**
     * T62：读一份简历，<b>保留下游的业务码</b>，交给调用方去判定 401 / 403 / 不存在。
     *
     * <p><b>为什么不复用旧方法</b>：T67 之前本类还有一个 {@code getResume()}，它写的是
     * {@code return resumeFeignClient.getResumeById(resumeId).getData();} ——
     * <b>把 code 丢掉了</b>。而 resume-service 的合同是"HTTP 一律 200、靠业务码区分"：
     *
     * <pre>
     * 本人/管理员 → 200 + 简历对象      非本人 → 403 无权限访问
     * 无 token    → 401 未授权          不存在 → 500 简历不存在
     * </pre>
     *
     * <p>丢掉 code ⇒ 401/403/不存在 三种情况全被压成 null ⇒ 上层一律 500"简历不存在"，
     * 既分不清"无权"与"没有"，也让"未登录"看起来像"服务器出错"。这就是 T62 的根因；
     * T67 把最后两个还在用旧方法的端点（{@code /calculate}、{@code /recommend}）也收敛到本方法，
     * <b>全类不再有第二份"吞 code"的实现</b>。
     *
     * <p><b>★ 这里没有任何一行显式传 token</b>：Authorization 是靠
     * {@code FeignAuthPropagationInterceptor} 从当前请求上下文【隐式透传】给
     * resume-service 的。所以改下游鉴权（T51/E3）或改那个拦截器时，
     * 必须同步评估 Controller 里每个读简历的端点 —— 否则它们会静默退化成"简历不存在"。
     *
     * @return 下游原始应答；{@code null} 表示调用没打通（超时 / 不可用 / 响应体解析失败）
     */
    @Override
    public Result<ResumeDTO> loadResume(Long resumeId) {
        try {
            return resumeFeignClient.getResumeById(resumeId);
        } catch (Exception e) {
            // 注意：这里刻意<b>不</b>返回"一个 code=500 的 Result"来冒充业务失败 ——
            // 调用方需要能区分"下游明确拒绝"和"根本没连上下游"，前者回 403，后者回 503。
            log.error("获取简历失败（下游调用未打通）: {}", resumeId, e);
            return null;
        }
    }

    /**
     * T67：只被 {@code /save} 用的"必得简历"通道。
     *
     * <p>任何非 200 的下游应答（无 token / 非本人 / 不存在）与"调用没打通"都按
     * {@code RESUME_NOT_FOUND} 抛出，<b>维持 /save 改动前的对外语义</b>（code 500）。
     *
     * <p>为什么不做三态翻译：{@code /save} 不在本单的三态矩阵里，顺手改它的对外契约
     * 会超出工单范围（本单只点名 {@code /calculate} 与 {@code /recommend}）。
     * 这里只做<b>通道收敛</b> —— 让全类只剩 {@link #loadResume} 一条读简历的路。
     */
    private ResumeDTO requireResume(Long resumeId) {
        Result<ResumeDTO> probe = loadResume(resumeId);
        if (probe == null
                || !ResultCode.SUCCESS.getCode().equals(probe.getCode())
                || probe.getData() == null) {
            throw new BusinessException(ResultCode.RESUME_NOT_FOUND);
        }
        return probe.getData();
    }

    private JobDetailDTO getJob(Long jobId) {
        try {
            return jobFeignClient.getJobDetail(jobId).getData();
        } catch (Exception e) {
            log.error("获取职位失败: {}", jobId, e);
            return null;
        }
    }

    /**
     * 拉取全部在招岗位。job-service 的 /list 内部已固定 status=1，
     * 所以这里拿到的都是"已上线"的岗位。
     *
     * <p>失败时返回空列表而不是抛异常：推荐页拿不到岗位时应该显示
     * "暂无在招岗位"，而不是整个页面 500。
     */
    private List<JobDetailDTO> listOnSaleJobs() {
        // 2026-10-21 修复：原实现只取**第一页 500 条**；在招岗位涨到 835 后，
        // 推荐只覆盖前 500 条，且顺序由 job-service 决定（猎聘把 BOSS 挤出去，
        // 表现为"BOSS 应推岗进不了 top20"）。现在按页拉全量并去重，C4 回退判据不变。
        Map<Long, JobDetailDTO> all = new LinkedHashMap<>();
        try {
            for (int pageNo = 1; pageNo <= 20; pageNo++) {
                Result<JobPageDTO> result = jobFeignClient.searchOnSaleJobs(pageNo, ON_SALE_PAGE_SIZE, false);
                JobPageDTO page = result == null ? null : result.getData();
                if (page == null || page.getRecords() == null || page.getRecords().isEmpty()) {
                    break;
                }
                for (JobDetailDTO j : page.getRecords()) {
                    if (j != null && j.getId() != null) {
                        all.putIfAbsent(j.getId(), j);
                    }
                }
                if (page.getTotal() != null && all.size() >= page.getTotal()) {
                    break;
                }
                if (page.getRecords().size() < ON_SALE_PAGE_SIZE) {
                    break;
                }
            }
        } catch (Exception e) {
            log.error("获取在招岗位列表失败", e);
        }
        return new ArrayList<>(all.values());
    }

    private RecommendItem buildRecommendItem(JobDetailDTO job, MatchScoreResult scored) {
        RecommendItem item = new RecommendItem();
        item.setJobId(job.getId());
        item.setTitle(job.getTitle());
        item.setCompanyName(job.getCompanyName());
        item.setCity(job.getCity());
        item.setSalaryRange(job.getSalaryRange());
        item.setExperienceRequired(job.getExperienceRequired());
        item.setEducationRequired(job.getEducationRequired());
        item.setWelfare(job.getWelfare());
        item.setMatchScore(scored.getTotal());
        item.setBand(scored.getBand());
        item.setBandLabel(scored.getBandLabel());
        item.setScoreDetail(JSON.toJSONString(scored));
        item.setSource(job.getSource());
        return item;
    }

    /**
     * 单条（简历, 岗位）打分：装配数据 + 调引擎。
     *
     * <p>打分本身全在 {@link MatchScoringEngine} 里（纯函数），这里只负责把
     * 跨服务拿到的简历、岗位与本库的关系图/技能表拼起来。
     */
    private MatchScoreResult scoreOne(ResumeDTO resume, JobDetailDTO job) {
        return scoreWithProfiles(resume, job).result;
    }

    /**
     * 与 {@link #scoreOne} 同一套装配，但把装配出来的两份画像一起带出来（T60/E5）。
     *
     * <p><b>为什么不另写一个只装画像的方法：</b>{@code ScoringDataLoader} 刻意
     * <b>不做跨请求缓存</b>（注释里写了：宁可多查一次，也不要"库改了内存没改"）。
     * 如果为了算薪资差距再调一次 {@code loadResumeProfile} / {@code loadJobSkillsByJob}，
     * 一次详情请求就会多跑 4 条 SQL，而且两条路径读到的数据可能在时间上差一点点。
     * 复用打分这一趟的产物，既省 SQL，也保证"展示的差距"和"参与打分的薪资"是同一份数据。
     */
    private Scored scoreWithProfiles(ResumeDTO resume, JobDetailDTO job) {
        ResumeProfile resumeProfile = scoringDataLoader.loadResumeProfile(resume);
        SkillRelationGraph graph = scoringDataLoader.loadRelationGraph();
        Map<Long, List<JobSkillRef>> jobSkillsByJob = scoringDataLoader.loadJobSkillsByJob();
        JobProfile jobProfile = scoringDataLoader.buildJobProfile(job, jobSkillsByJob);

        Scored scored = new Scored();
        scored.result = MatchScoringEngine.score(resumeProfile, jobProfile, graph);
        scored.resumeProfile = resumeProfile;
        scored.jobProfile = jobProfile;
        return scored;
    }

    /** 一次打分的产物：分数 + 参与这次打分的简历/岗位画像。 */
    private static final class Scored {
        private MatchScoreResult result;
        private ResumeProfile resumeProfile;
        private JobProfile jobProfile;
    }

    private MatchResponse convertToResponse(MatchRecord record) {
        MatchResponse response = new MatchResponse();
        response.setId(record.getId());
        response.setUserId(record.getUserId());
        response.setResumeId(record.getResumeId());
        response.setJobId(record.getJobId());
        response.setMatchScore(record.getMatchScore());
        response.setScoreDetail(record.getScoreDetail());
        // 档位是从库里存的 scoreDetail JSON 里回读的（match_record 没有单独的 band 列）。
        // 旧数据里没有 band 字段 → 这里保持 null，前端按"档位缺失"降级显示即可（需求书 4.5：
        // 容忍旧格式，不做数据迁移）。解析失败也不能让整个响应炸掉。
        try {
            if (record.getScoreDetail() != null && !record.getScoreDetail().isBlank()) {
                MatchScoreResult stored = JSON.parseObject(record.getScoreDetail(), MatchScoreResult.class);
                if (stored != null) {
                    response.setBand(stored.getBand());
                    response.setBandLabel(stored.getBandLabel());
                }
            }
        } catch (Exception e) {
            log.warn("回读历史 match_record.score_detail 的档位失败（按旧数据降级处理）: id={}", record.getId(), e);
        }
        response.setIsFavorite(record.getIsFavorite());
        response.setIsIgnored(record.getIsIgnored());
        return response;
    }
}
