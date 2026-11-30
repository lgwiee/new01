package com.smartrecruit.match.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.match.client.CollectorApplyClient;
import com.smartrecruit.match.client.CollectorInboundItem;
import com.smartrecruit.match.client.CollectorJobItem;
import com.smartrecruit.match.dto.ApplyInboundSyncResult;
import com.smartrecruit.match.dto.ApplyQueueDraftResponse;
import com.smartrecruit.match.dto.ApplyQueueGreetingRequest;
import com.smartrecruit.match.dto.ApplyQueuePage;
import com.smartrecruit.match.dto.ApplyQueueScoreDetail;
import com.smartrecruit.match.dto.ApplyQueueSearchRequest;
import com.smartrecruit.match.dto.ApplyQueueSearchResult;
import com.smartrecruit.match.dto.ApplyQueueSendRequest;
import com.smartrecruit.match.dto.ApplyQueueStats;
import com.smartrecruit.match.dto.ApplyQueueStatusRequest;
import com.smartrecruit.match.dto.ApplyQueueView;
import com.smartrecruit.match.dto.ApplicationCreateRequest;
import com.smartrecruit.match.dto.AiApplicationResult;
import com.smartrecruit.match.dto.AiLandingResult;
import com.smartrecruit.match.dto.ApplicationView;
import com.smartrecruit.match.dto.GreetingDraftResponse;
import com.smartrecruit.match.entity.ApplyActionLog;
import com.smartrecruit.match.entity.ApplyQueue;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.idempotency.ConfirmTokenService;
import com.smartrecruit.match.mapper.ApplyActionLogMapper;
import com.smartrecruit.match.mapper.ApplyQueueMapper;
import com.smartrecruit.match.mapper.ScoringDataMapper;
import com.smartrecruit.match.scoring.ApplyQueueScorer;
import com.smartrecruit.match.scoring.model.JobSkillRow;
import com.smartrecruit.match.service.ApplicationService;
import com.smartrecruit.match.service.ApplyQueueService;
import com.smartrecruit.match.service.GreetingDraftService;
import com.smartrecruit.match.support.BossPostings;
import com.smartrecruit.match.support.GreetingFingerprint;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * T221 审阅队列实现。
 *
 * <p><b>最重要的一条纪律</b>：AI 在这里只做检索、打分、起草；
 * {@link #send} 是唯一能写 SENT 的地方，而且必须同时满足
 * 「用户点过通过」「请求体 confirm=true」「请求体携带的文案快照与库内当前文案逐字一致」
 * （T222 ②）「采集端回读 DOM 成功」。
 * 没有任何定时投递、批量发送或静默代发。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApplyQueueServiceImpl implements ApplyQueueService {

    static final String PENDING = "PENDING";
    static final String APPROVED = "APPROVED";
    static final String REJECTED = "REJECTED";
    static final String SENT = "SENT";
    static final String FAILED = "FAILED";

    /** T230 来源。 */
    static final String SEARCH = "SEARCH";
    static final String INBOUND = "INBOUND";

    private static final int DEFAULT_INBOUND_LIMIT = 10;
    /** 每条会话采集端要打开一次（约 1~2 秒）再抓一次岗位链接，20 条已经贴近 90s 读超时，不放更宽。 */
    private static final int MAX_INBOUND_LIMIT = 20;

    /**
     * T230 列表排序：已评分在前、未评分沉底；其后才是 score DESC。
     *
     * <p><b>为什么必须排在 SQL 里而不是查出来再用 Java 排</b>：列表是分页的 ——
     * 未评分行若按 score 混在第 1 页，会把本该在前面的已评分行挤到第 2 页，页内排序救不回来。
     *
     * <p>括号里的表达式必须与 {@link ApplyQueueScorer#isScored} 同口径
     * （reason 以「技能=」开头 **且** hit/miss 不全空）。改一处就要改另一处，由
     * {@code ApplyQueueScorerT230Test} 两头对钉。
     */
    static final String ORDER_BY_SCORED_FIRST = "ORDER BY (reason LIKE '技能=%' "
            // 技能串要先去掉分隔符再判空：只剩 ",," 的串 Java 侧 split 出来是空列表（=未评分），
            // SQL 侧若只看 <> '' 会把它当已评分，同一个岗位在排序和响应里口径不一致（T231）。
            + "AND (REPLACE(COALESCE(hit_skills,''), ',', '') <> '' "
            + "OR REPLACE(COALESCE(miss_skills,''), ',', '') <> '')) DESC,"
            + "score DESC,created_at DESC,id DESC";

    /** 无岗位链接的会话用这个前缀合成稳定键（同 {@link #resolveJobUrl} 的 {@code synthetic:} 约定）。 */
    private static final String INBOUND_KEY_PREFIX = "inbound:";

    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 50;
    private static final int MAX_GREETING_CHARS = 120;

    private final ApplyQueueMapper queueMapper;
    private final ApplyActionLogMapper actionLogMapper;
    private final ScoringDataMapper scoringDataMapper;
    private final GreetingDraftService greetingDraftService;
    private final CollectorApplyClient collector;
    private final ConfirmTokenService confirmTokens;
    private final ApplicationService applicationService;

    // ==================== ① 检索入库 ====================

    @Override
    public ApplyQueueSearchResult search(Long userId, String authorization, ApplyQueueSearchRequest request) {
        String keyword = request == null ? null : trim(request.getKeyword());
        if (!hasText(keyword)) {
            throw new IllegalArgumentException("搜索关键词不能为空");
        }
        int limit = request.getLimit() == null ? DEFAULT_LIMIT : request.getLimit();
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("检索数量必须在 1~" + MAX_LIMIT + " 之间");
        }
        String city = trim(request.getCity());

        ResumeDTO resume = queueMapper.selectLatestResumeByUserId(userId);
        List<String> resumeSkills = loadResumeSkillNames(resume);
        String expectedCity = resume == null ? null : resume.getExpectedCity();
        String expectedSalary = resume == null ? null : resume.getExpectedSalary();

        List<CollectorJobItem> found = collector.search(keyword, city, limit);
        String batchId = UUID.randomUUID().toString().replace("-", "").substring(0, 32);
        int newCount = 0;
        List<ApplyQueueView> items = new ArrayList<>();

        for (CollectorJobItem job : found) {
            String jobUrl = resolveJobUrl(job);
            String posting = bossPosting(jobUrl);
            if (posting != null) {
                ApplyQueue existing = queueMapper.findByPosting(userId, posting);
                if (existing != null) {
                    Long jobId = verifiedJobId(existing);
                    if (jobId != null) {
                        associateJob(existing, jobId);
                    }
                    items.add(toView(existing, jobId));
                    continue;
                }
                jobUrl = posting;
            }
            ApplyQueueScorer.Breakdown score = ApplyQueueScorer.score(keyword, expectedCity, expectedSalary,
                    resumeSkills, job.getTitle(), job.getCity(), job.getDistrict(),
                    job.getSalary(), job.getSkills());

            ApplyQueue row = new ApplyQueue();
            row.setUserId(userId);
            row.setJobUrl(jobUrl);
            row.setJobId(posting == null ? null : queueMapper.findLocalJobId(posting));
            row.setTitle(trimTo(job.getTitle(), 128));
            row.setCompany(trimTo(job.getCompany(), 128));
            row.setCity(trimTo(job.getCity(), 64));
            row.setSalary(trimTo(job.getSalary(), 64));
            row.setPlatform("BOSS");
            row.setSource(SEARCH);
            row.setScore(score.total);
            row.setReason(trimTo(score.reason, 500));
            row.setHitSkills(join(score.hitSkills));
            row.setMissSkills(join(score.missSkills));
            row.setStatus(PENDING);
            row.setBatchId(batchId);
            try {
                queueMapper.insert(row);
                newCount++;
            } catch (DuplicateKeyException e) {
                // 同用户同链接已入队：保留原来的审阅状态（含用户已经跳过的），不覆盖。
                row = queueMapper.selectOne(new LambdaQueryWrapper<ApplyQueue>()
                        .eq(ApplyQueue::getUserId, userId)
                        .eq(ApplyQueue::getJobUrl, jobUrl)
                        .last("LIMIT 1"));
                if (row == null) {
                    log.warn("唯一键冲突但没查到原行，跳过该条：userId={}, jobUrl={}", userId, jobUrl);
                    continue;
                }
            }
            items.add(toView(row));
        }

        record(userId, null, "SEARCH", "batchId=" + batchId + ", found=" + found.size()
                + ", new=" + newCount + ", keyword=" + keyword + ", city=" + city);
        log.info("T221 检索完成：userId={}, batchId={}, found={}, new={}", userId, batchId, found.size(), newCount);

        ApplyQueueSearchResult result = new ApplyQueueSearchResult();
        result.setBatchId(batchId);
        result.setFound(found.size());
        result.setNewCount(newCount);
        result.setItems(items);
        return result;
    }

    @Override
    public ApplyQueueView addJob(Long userId, Long jobId, Long resumeId) {
        if (jobId == null || jobId <= 0) {
            throw new IllegalArgumentException("岗位 ID 无效");
        }
        JobDetailDTO job = queueMapper.selectLocalJob(jobId);
        String posting = job == null ? null : bossPosting(job.getSourceUrl());
        if (posting == null) {
            throw new IllegalArgumentException("该岗位没有可用的 BOSS 职位链接，可在计划中记录并前往原平台沟通");
        }
        ResumeDTO resume = resumeId == null ? null : selectedResume(userId, resumeId);
        ApplyQueue existing = queueMapper.findByPosting(userId, posting);
        if (existing != null) {
            associateJob(existing, jobId);
            return toView(existing);
        }
        if (resume == null) {
            resume = queueMapper.selectLatestResumeByUserId(userId);
        }
        List<String> skills = scoringDataMapper.selectJobSkills(jobId).stream().map(JobSkillRow::getSkillName).toList();
        ApplyQueueScorer.Breakdown score = ApplyQueueScorer.score("", resume == null ? null : resume.getExpectedCity(),
                resume == null ? null : resume.getExpectedSalary(), loadResumeSkillNames(resume), job.getTitle(),
                job.getCity(), null, job.getSalaryRange(), skills);
        ApplyQueue row = new ApplyQueue();
        row.setUserId(userId);
        row.setJobId(jobId);
        row.setJobUrl(posting);
        row.setTitle(trimTo(job.getTitle(), 128));
        row.setCompany(trimTo(job.getCompanyName(), 128));
        row.setCity(trimTo(job.getCity(), 64));
        row.setSalary(trimTo(job.getSalaryRange(), 64));
        row.setPlatform("BOSS");
        row.setScore(score.total);
        row.setReason(trimTo(score.reason, 500));
        row.setHitSkills(join(score.hitSkills));
        row.setMissSkills(join(score.missSkills));
        row.setStatus(PENDING);
        try {
            queueMapper.insert(row);
        } catch (DuplicateKeyException e) {
            existing = queueMapper.findByPosting(userId, posting);
            if (existing == null) {
                throw e;
            }
            associateJob(existing, jobId);
            return toView(existing);
        }
        record(userId, row.getId(), "ADD_JOB", "jobId=" + jobId);
        return toView(row);
    }

    @Override
    public ApplyQueueView get(Long userId, Long id) {
        ApplyQueue row = requireOwned(userId, id);
        return toView(row, verifiedJobId(row));
    }

    @Override
    public ApplicationView track(Long userId, Long id, Long matchId) {
        ApplyQueue row = requireOwned(userId, id);
        Long jobId = verifiedJobId(row);
        if (jobId == null) {
            throw new IllegalArgumentException("该队列岗位尚未关联站内职位，请先在职位页找到对应岗位");
        }
        associateJob(row, jobId);
        ApplicationCreateRequest request = new ApplicationCreateRequest();
        request.setJobId(jobId);
        request.setMatchId(matchId);
        request.setSource(matchId == null ? "MANUAL" : "RECOMMEND");
        return applicationService.track(userId, request);
    }

    // ==================== ② 列表 / 统计 ====================

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApplyQueuePage list(Long userId, String status, String batchId, String source, int page, int size) {
        int p = Math.max(1, page);
        int s = size < 1 ? 20 : Math.min(size, 100);
        String statusFilter = emptyToNull(status);
        String batchIdFilter = emptyToNull(batchId);
        String sourceFilter = sourceFilter(source);
        LambdaQueryWrapper<ApplyQueue> query = new LambdaQueryWrapper<ApplyQueue>()
                .eq(ApplyQueue::getUserId, userId)
                .eq(StringUtils.hasLength(statusFilter), ApplyQueue::getStatus, statusFilter)
                .eq(StringUtils.hasLength(batchIdFilter), ApplyQueue::getBatchId, batchIdFilter)
                .eq(StringUtils.hasLength(sourceFilter), ApplyQueue::getSource, sourceFilter)
                .last(ORDER_BY_SCORED_FIRST);
        Page<ApplyQueue> rows = queueMapper.selectPage(new Page<>(p, s), query);
        ApplyQueuePage result = new ApplyQueuePage();
        result.setRecords(resolveJobsForViews(rows.getRecords()));
        result.setTotal(rows.getTotal());
        result.setPage(p);
        result.setSize(s);
        return result;
    }

    /** source 大小写不敏感；与 status 同口径 —— 乱传的值过滤出 0 行，不报错也不当成"不过滤"。 */
    private static String sourceFilter(String source) {
        String value = emptyToNull(source);
        return value == null ? null : value.toUpperCase(java.util.Locale.ROOT);
    }

    @Override
    public ApplyQueueStats stats(Long userId) {
        ApplyQueueStats stats = new ApplyQueueStats();
        for (Map<String, Object> row : queueMapper.countByStatus(userId)) {
            int count = row.get("cnt") instanceof Number n ? n.intValue() : 0;
            switch (String.valueOf(row.get("status"))) {
                case PENDING -> stats.setPending(count);
                case APPROVED -> stats.setApproved(count);
                case SENT -> stats.setSent(count);
                case REJECTED -> stats.setRejected(count);
                case FAILED -> stats.setFailed(count);
                default -> { /* 未知状态不进统计卡，但记录照常显示 */ }
            }
        }
        for (Map<String, Object> row : queueMapper.countBySource(userId)) {
            int count = row.get("cnt") instanceof Number n ? n.intValue() : 0;
            if (SEARCH.equals(String.valueOf(row.get("source")))) {
                stats.setSearchCount(count);
            } else if (INBOUND.equals(String.valueOf(row.get("source")))) {
                stats.setInboundCount(count);
            }
        }
        return stats;
    }

    // ==================== ②b INBOUND：主动找上门的会话（T230） ====================

    @Override
    public ApplyInboundSyncResult syncInbound(Long userId, Integer limit) {
        int n = limit == null ? DEFAULT_INBOUND_LIMIT : limit;
        if (n < 1 || n > MAX_INBOUND_LIMIT) {
            throw new IllegalArgumentException("拉取数量必须在 1~" + MAX_INBOUND_LIMIT + " 之间");
        }
        List<CollectorInboundItem> found;
        try {
            // 令牌把 userId 绑进签名：采集端据此核对"浏览器里登录的 BOSS 账号"是否就是这个人。
            found = collector.inbound(userId, confirmTokens.issueInbound(userId), n);
        } catch (RuntimeException e) {
            // 采集端没开 / 读会话失败：一行都不写，但把"试过且失败"留下，别让它看起来像"没人找我"。
            record(userId, null, "INBOUND_SYNC_FAIL", trimTo(String.valueOf(e.getMessage()), 400));
            throw e;
        }

        ApplyInboundSyncResult result = new ApplyInboundSyncResult();
        result.setFound(found.size());
        List<ApplyQueueView> views = new ArrayList<>();
        // 简历只在真要打分时才读一次（大多数 INBOUND 命不中库内岗位，根本用不上）。
        InboundContext context = new InboundContext();

        for (CollectorInboundItem item : found) {
            if (hasText(item.getError())) {
                // 采集端逐条读会话，单条超时不影响整批 —— 但要数出来，别让用户以为"就只有这么多人找我"。
                result.setSkipped(result.getSkipped() + 1);
                log.warn("T230 采集端未读到第 {} 条会话：{}", item.getIndex(), trimTo(item.getError(), 200));
                continue;
            }
            String key = inboundKey(item);
            if (key == null) {
                // 既没抓到岗位链接、又切不出对方和岗位名 —— 没有任何稳定标识，无法幂等，只能不收。
                result.setSkipped(result.getSkipped() + 1);
                continue;
            }
            String summary = inboundSummary(item);
            ApplyQueue existing = queueMapper.findByPosting(userId, key);
            if (existing == null) {
                ApplyQueue row = buildInboundRow(userId, item, key, context);
                try {
                    queueMapper.insert(row);
                    result.setCreated(result.getCreated() + 1);
                    views.add(withPeer(toView(row, row.getJobId()), item));
                    continue;
                } catch (DuplicateKeyException e) {
                    // 并发同步撞唯一键：按"已存在"处理，不新建第二行。
                    existing = queueMapper.selectOne(new LambdaQueryWrapper<ApplyQueue>()
                            .eq(ApplyQueue::getUserId, userId)
                            .eq(ApplyQueue::getJobUrl, key)
                            .last("LIMIT 1"));
                    if (existing == null) {
                        log.warn("T230 唯一键冲突但没查到原行，跳过该会话：userId={}, key={}", userId, trimTo(key, 80));
                        result.setSkipped(result.getSkipped() + 1);
                        continue;
                    }
                }
            }
            // 冲突即更新：只刷最后一句 + 来源 + 时间，status 一个字不动。
            if (queueMapper.touchInbound(userId, existing.getId(), summary) > 0) {
                existing.setInboundSummary(summary);
                existing.setSource(INBOUND);
                result.setUpdated(result.getUpdated() + 1);
            } else {
                result.setUnchanged(result.getUnchanged() + 1);
            }
            views.add(withPeer(toView(existing, verifiedJobId(existing)), item));
        }
        result.setItems(views);

        record(userId, null, "INBOUND_SYNC", "found=" + result.getFound() + ", new=" + result.getCreated()
                + ", updated=" + result.getUpdated() + ", unchanged=" + result.getUnchanged()
                + ", skipped=" + result.getSkipped());
        log.info("T230 「谁来找我」同步完成：userId={}, found={}, new={}, updated={}, unchanged={}, skipped={}",
                userId, result.getFound(), result.getCreated(), result.getUpdated(),
                result.getUnchanged(), result.getSkipped());
        return result;
    }

    /** 把「对方姓名」带进响应视图（名单从采集端条目取，取不到就用摘要前缀）。 */
    private static ApplyQueueView withPeer(ApplyQueueView view, CollectorInboundItem item) {
        String peer = trim(item.getPeerName());
        if (!hasText(peer)) {
            String summary = view.getInboundSummary();
            int idx = summary == null ? -1 : summary.indexOf('：');
            peer = idx > 0 ? summary.substring(0, idx) : null;
        }
        view.setPeerName(peer);
        return view;
    }

    /**
     * 会话的幂等键。
     *
     * <p>抓到了 BOSS 岗位链接 → 用归一化后的链接（与检索入库同一个键，所以我搜过的岗位
     * 若对方也来找了我，会落到同一行上）。没抓到 → 用「对方 + 公司 + 岗位」合成
     * {@code inbound:<uuid>}：{@code uk_user_url} 对 NULL 不去重，直接留空会让同一个会话
     * 每同步一次多一行。
     *
     * @return 键；三样信息都没有时返回 null（无法幂等，调用方跳过）
     */
    private static String inboundKey(CollectorInboundItem item) {
        String posting = bossPosting(item.getJobUrl());
        if (posting != null) {
            return posting;
        }
        String peer = trim(item.getPeerName());
        String title = trim(item.getJobTitle());
        if (!hasText(peer) && !hasText(title)) {
            return null;
        }
        String seed = peer + "|" + trim(item.getCompany()) + "|" + title;
        return INBOUND_KEY_PREFIX + UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8));
    }

    /** 「滕女士：方便发一份你的简历过来吗」—— 姓名在前，页面按首个「：」拆开加粗。 */
    private static String inboundSummary(CollectorInboundItem item) {
        String peer = trim(item.getPeerName());
        // 会话气泡的 innerText 常带换行（多行消息），摘要里压成单空格 —— 前端是一行小字，
        // 留换行会把行高撑开；这不是改内容，只是同一个句子换个写法。
        String last = trim(item.getLastMessage());
        if (last != null) {
            last = last.replaceAll("\\s*\\R\\s*", " ").trim();
        }
        String summary;
        if (hasText(peer) && hasText(last)) {
            summary = peer + "：" + last;
        } else {
            summary = hasText(peer) ? peer : (last == null ? "" : last);
        }
        return trimTo(summary, 255);
    }

    /** 一次同步内的懒加载缓存：简历与简历技能最多各读一次，且只在真要打分时才读。 */
    private static final class InboundContext {
        private boolean loaded;
        private ResumeDTO resume;
        private List<String> resumeSkills = Collections.emptyList();
    }

    /** 组装一条新的 INBOUND 行。有技能数据才打分；没有就是「未评分」（score=0 + 未评分 reason）。 */
    private ApplyQueue buildInboundRow(Long userId, CollectorInboundItem item, String key, InboundContext ctx) {
        String posting = key.startsWith(INBOUND_KEY_PREFIX) ? null : key;
        Long jobId = posting == null ? null : queueMapper.findLocalJobId(posting);
        List<String> skills = new ArrayList<>(item.getSkills());
        if (skills.isEmpty() && jobId != null) {
            // 采集端不回技能：岗位链接命中库内岗位时，技能从我们自己的 job_skill 里取。
            skills = scoringDataMapper.selectJobSkills(jobId).stream()
                    .map(JobSkillRow::getSkillName).filter(ApplyQueueServiceImpl::hasText).toList();
        }
        String title = hasText(item.getJobTitle()) ? trimTo(item.getJobTitle(), 128)
                : "与" + (hasText(item.getPeerName()) ? item.getPeerName().trim() : "对方") + "的沟通";

        ApplyQueue row = new ApplyQueue();
        row.setUserId(userId);
        row.setSource(INBOUND);
        row.setPlatform("BOSS");
        row.setStatus(PENDING);
        row.setJobUrl(key);
        row.setJobId(jobId);
        row.setTitle(title);
        // 对方公司为空时退而显示对方职位（如「人事主管」），别让这一行看起来什么信息都没有。
        row.setCompany(trimTo(hasText(item.getCompany()) ? item.getCompany() : item.getRole(), 128));
        row.setCity(trimTo(item.getCity(), 64));
        row.setSalary(trimTo(item.getSalary(), 64));
        row.setInboundSummary(inboundSummary(item));

        if (skills.isEmpty()) {
            // 没技能就不评分：score=0，reason 用未评分文案（不以「技能=」开头，isScored 自然判 false）。
            row.setScore(0);
            row.setReason(ApplyQueueScorer.UNSCORED_REASON);
            return row;
        }
        if (!ctx.loaded) {
            ctx.loaded = true;
            ctx.resume = queueMapper.selectLatestResumeByUserId(userId);
            ctx.resumeSkills = loadResumeSkillNames(ctx.resume);
        }
        ApplyQueueScorer.Breakdown score = ApplyQueueScorer.score("",
                ctx.resume == null ? null : ctx.resume.getExpectedCity(),
                ctx.resume == null ? null : ctx.resume.getExpectedSalary(),
                ctx.resumeSkills, title, item.getCity(), null, item.getSalary(), skills);
        row.setScore(score.total);
        row.setReason(trimTo(score.reason, 500));
        row.setHitSkills(join(score.hitSkills));
        row.setMissSkills(join(score.missSkills));
        return row;
    }

    // ==================== ③ 通过 / 跳过 ====================

    @Override
    public ApplyQueueView changeStatus(Long userId, Long id, ApplyQueueStatusRequest request) {
        String target = request == null ? null : request.getStatus();
        if (!APPROVED.equals(target) && !REJECTED.equals(target)) {
            throw new IllegalArgumentException("只支持 APPROVED（通过）或 REJECTED（跳过）");
        }
        ApplyQueue row = requireOwned(userId, id);
        if (SENT.equals(row.getStatus()) || REJECTED.equals(row.getStatus())) {
            throw new IllegalArgumentException("当前状态「" + row.getStatus() + "」不能再改成「" + target + "」");
        }
        String before = row.getStatus();
        row.setStatus(target);
        queueMapper.updateById(row);
        record(userId, id, APPROVED.equals(target) ? "APPROVE" : "REJECT", before + " -> " + target);
        return toView(row, verifiedJobId(row));
    }

    // ==================== ④ 招呼语起草 / 改写 ====================

    @Override
    public ApplyQueueDraftResponse draft(Long userId, String authorization, Long id, Long resumeId) {
        ApplyQueue row = requireOwned(userId, id);
        ApplyQueueDraftResponse response = new ApplyQueueDraftResponse();
        ResumeDTO resume = resumeId == null ? null : selectedResume(userId, resumeId);
        Long jobId = verifiedJobId(row);

        // 能命中我们库里的岗位 → 复用 T211（同一套事实约束与 Guard，不另起一份口径）。
        if (jobId != null) {
            if (resume == null) {
                resume = queueMapper.selectLatestResumeByUserId(userId);
            }
            if (resume != null) {
                GreetingDraftResponse draft = greetingDraftService.draft(authorization, resume, jobId);
                String text = trimTo(draft.getText(), MAX_GREETING_CHARS);
                row.setGreeting(text);
                queueMapper.updateById(row);
                record(userId, id, "DRAFT", "T211 reuse, jobId=" + jobId
                        + ", fallback=" + draft.isFallback());
                response.setGreeting(text);
                response.setUsedFacts(draft.getUsedFacts() == null ? Collections.emptyList() : draft.getUsedFacts());
                response.setFallback(draft.isFallback());
                response.setNote(draft.getNote());
                return response;
            }
        }

        // 未命中库内岗位：T211 需要库内 jobId 才能取岗位技能，这里用已算出的命中技能
        // 拼一段中性模板。不调 AI、不消耗用户额度，且用户可以任意改写。
        String text = trimTo(templateGreeting(row), MAX_GREETING_CHARS);
        row.setGreeting(text);
        queueMapper.updateById(row);
        record(userId, id, "DRAFT", "template fallback (no local jobId)");
        response.setGreeting(text);
        response.setUsedFacts(splitSkills(row.getHitSkills()));
        response.setFallback(true);
        response.setNote(INBOUND.equals(row.getSource())
                ? "这条会话的岗位尚未命中系统内岗位，已用中性模板生成回复；可以直接修改后再发送。"
                : "该岗位尚未命中系统内岗位，已用命中技能生成中性招呼语；可以直接修改后再发送。");
        return response;
    }

    @Override
    public ApplyQueueView updateGreeting(Long userId, Long id, ApplyQueueGreetingRequest request) {
        String greeting = request == null ? null : request.getGreeting();
        if (!hasText(greeting)) {
            throw new IllegalArgumentException("招呼语不能为空");
        }
        if (greeting.codePointCount(0, greeting.length()) > MAX_GREETING_CHARS) {
            throw new IllegalArgumentException("招呼语不能超过 " + MAX_GREETING_CHARS + " 字");
        }
        ApplyQueue row = requireOwned(userId, id);
        if (SENT.equals(row.getStatus())) {
            throw new IllegalArgumentException("已经发送的招呼语不能再改");
        }
        row.setGreeting(greeting);
        queueMapper.updateById(row);
        record(userId, id, "GREETING_EDIT", "length=" + greeting.codePointCount(0, greeting.length()));
        return toView(row, verifiedJobId(row));
    }

    // ==================== ⑤ 真实发送（唯一的 SENT 写入口） ====================

    @Override
    public ApplyQueueView send(Long userId, Long id, ApplyQueueSendRequest request) {
        // 闸门 1：用户在弹窗里点过「确认发送这一条」。缺 true 一律不发。
        if (request == null || !Boolean.TRUE.equals(request.getConfirm())) {
            throw new IllegalArgumentException("必须显式确认（confirm=true）后才能发送");
        }
        // 闸门 2（T222 ②）：必须带上"弹窗里展示的那份全文"和它的指纹。
        // 为什么要前端带过来、而不是后端自己再读一次库：后端读到的永远是**当前**那一份，
        // 它没有任何办法知道用户刚才看到的是哪一份 —— 这正是本单要堵的那个洞。
        String snapshot = request.getGreeting();
        String snapshotHash = request.getGreetingHash();
        if (!hasText(snapshot) || !hasText(snapshotHash)) {
            throw new IllegalArgumentException(
                    "必须携带确认弹窗中展示的文案（greeting）与文案指纹（greetingHash）");
        }

        // 闸门 4 前移（T229）：请求体自洽是**纯请求级**校验，没必要先读库。
        // 顺序理由：请求本身就不成立时，连"这条队列记录存在吗"都不该去查 ——
        // 少一次 DB 往返，也让"闸门在读库之前"这条约束成立。
        if (!GreetingFingerprint.matches(snapshot, snapshotHash)) {
            throw new IllegalArgumentException("文案指纹与文案不一致，请重新打开确认弹窗后再发送");
        }

        ApplyQueue row = requireOwned(userId, id);
        // 闸门 3：必须先「通过」。FAILED 允许重试，但重试仍要走这一步和上面的确认。
        if (!APPROVED.equals(row.getStatus()) && !FAILED.equals(row.getStatus())) {
            throw new IllegalArgumentException("只有「已通过」或「发送失败」的记录可以发送");
        }
        if (!hasText(row.getGreeting())) {
            throw new IllegalArgumentException("请先生成招呼语再发送");
        }
        if (!hasText(row.getJobUrl())) {
            throw new IllegalArgumentException("该岗位没有可用链接，不能发送");
        }

        // 闸门 5（T222 ②）：与库内当前 greeting **trim 后逐字一致**。
        // 不一致说明用户看到的那份已经过期（典型路径：先开弹窗、又在行内点了「生成招呼语」
        // 重新起草，库里的文本当场被换掉，而弹窗还是旧的）——
        // 此时唯一正确的动作是**不发**，并让前端刷新成新文案后重新确认。
        // 用 409（ResultCode.APPLY_GREETING_CHANGED）而不是 400：请求合法，是与当前数据冲突了。
        if (!row.getGreeting().trim().equals(snapshot.trim())) {
            log.warn("T222 文案快照过期，拒绝发送：userId={}, queueId={}, snapshotHash={}",
                    userId, id, snapshotHash);
            record(userId, id, "APPLY_SEND_REJECTED",
                    "文案已更新，拒绝发送；snapshotHash=" + trimTo(snapshotHash, 64));
            throw new BusinessException(ResultCode.APPLY_GREETING_CHANGED);
        }

        // 队列按应用用户和链接检查，采集端按已核验的 BOSS 账号和岗位检查。
        ApplyQueue recent = queueMapper.findRecentSent(userId, row.getJobUrl());
        if (recent != null && !recent.getId().equals(id)) {
            throw new IllegalArgumentException("该岗位 24 小时内已经发送过，不能重复投递");
        }

        String sentText = snapshot;
        String jobUrl = row.getJobUrl().strip();

        // 契约 §2：调采集端之前先写 APPLY_SEND_START
        record(userId, id, "APPLY_SEND_START", "jobUrl=" + trimTo(jobUrl, 200)
                + "；greetingHash=" + trimTo(snapshotHash, 64)
                + "；签发绑定已确认文案的发送凭证");

        String token = confirmTokens.issue(userId, jobUrl, sentText);
        CollectorApplyClient.SendResult result = collector.send(userId, jobUrl, sentText, token);
        String sendNote = null;

        if (result.isSent()) {
            // 200 + sent=true：本次真实发出并回读到 DOM
            row.setStatus(SENT);
            LocalDateTime sentAt = parseReceiptTime(result.getAt());
            row.setSentAt(sentAt == null ? LocalDateTime.now() : sentAt);
            row.setFailReason(null);
            // T222 ②：把**实际发送的文本**落进 detail —— 事后对账时能回答
            // "这条 SENT 到底发了哪句话"，而不是只知道"发成功了"。
            record(userId, id, "APPLY_SEND_OK", "SUCCESS how=" + result.getHow()
                    + "；at=" + result.getAt() + "；snippet=" + trimTo(result.getSnippet(), 60)
                    + "；greeting=" + sentText);
        } else if (result.isAlreadySent()) {
            row.setStatus(SENT);
            row.setSentAt(parseReceiptTime(result.getAt()));
            row.setFailReason(null);
            sendNote = "24 小时内已发过：" + trimTo(result.getReason(), 120);
            record(userId, id, "APPLY_SEND_OK", "ALREADY_SENT(409)：" + trimTo(result.getReason(), 160)
                    + "；at=" + result.getAt());
        } else {
            // 400/403/500/502 或 200+sent=false：失败，failReason 用采集端中文原文
            row.setStatus(FAILED);
            row.setFailReason(trimTo(result.getReason(), 255));
            record(userId, id, "APPLY_SEND_FAIL", trimTo(result.getReason(), 160)
                    + "；greeting=" + sentText
                    + "；再次发送需要用户重新确认");
        }
        queueMapper.updateById(row);
        log.info("T221 发送结局：userId={}, queueId={}, sent={}, alreadySent={}",
                userId, id, result.isSent(), result.isAlreadySent());
        // T229：已发送（含 409「24h 已发过」对账）→ 自动落投递记录：外部岗位先落 job 表、
        // 回填队列 job_id，再 upsert 一条 已投递/AI 的投递记录。FAILED 不走这里。
        // 落库失败不能把发送结果带崩 —— 招呼语已经发出去了是既成事实，失败只提示并留痕（见 landAfterSent）。
        String landNote = SENT.equals(row.getStatus())
                ? landAfterSent(userId, row, result.isAlreadySent()) : null;
        ApplyQueueView view = toView(row, verifiedJobId(row));
        // 两条提示都要给：409 分支有"24 小时内已发过"，落库失败有"投递记录没写进去"。
        // 早先二选一，409 那条会把落库失败盖掉（T231 审查指出）。
        view.setSendNote(joinNotes(sendNote, landNote));
        return view;
    }

    // ==================== ⑥ 对账补记（T229） ====================

    /**
     * T229：把一条<b>已发送</b>的队列行落成投递记录（幂等）。
     *
     * <p>给谁用：本单上线之前就已经 SENT 的行、以及像 id=21 那样被<b>人工对账</b>改成 SENT 的行 ——
     * 它们没有经过 {@link #send} 的自动落库，这里是唯一能补上的入口。重复调用多少次都只有一条。
     *
     * <p>不碰采集端、不发任何东西：这条路径上从头到尾都没有外部调用。
     * "必须是 SENT 才能落"在落库服务里判（同一道闸管住 {@code send()} 与这里）。
     */
    @Override
    public AiLandingResult syncApplication(Long userId, Long id) {
        requireOwned(userId, id);
        AiLandingResult result = applicationService.landSentApplication(userId, id, false);
        record(userId, id, "APPLY_LAND_OK", describeLanding(result) + "；via=sync-application");
        return result;
    }

    /**
     * 发送成功后的自动落库。<b>绝不向上抛</b>：此时招呼语已经发到平台上了，
     * 因为"投递记录没写进去"就让用户看到"发送失败"，他会再发一遍 —— 那才是真事故。
     *
     * @return 给用户看的提示；落库成功返回 {@code null}
     */
    /** 把多条要告诉用户的提示拼起来（都用「；」分隔，空的不占位）。 */
    static String joinNotes(String... notes) {
        StringBuilder sb = new StringBuilder();
        for (String note : notes) {
            if (note == null || note.isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("；");
            }
            sb.append(note.trim());
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private String landAfterSent(Long userId, ApplyQueue row, boolean alreadySent) {
        try {
            AiLandingResult result = applicationService.landSentApplication(userId, row.getId(), alreadySent);
            // result 为 null 只可能是替身对象（单测里的 mock）；真实实现恒返回结果。这里只取 jobId，不依赖其它字段。
            if (result != null && result.getJobId() != null) {
                row.setJobId(result.getJobId());
            }
            record(userId, row.getId(), "APPLY_LAND_OK", describeLanding(result) + "；via=send");
            return null;
        } catch (RuntimeException e) {
            log.error("T229 发送成功但投递记录落库失败：userId={}, queueId={}", userId, row.getId(), e);
            record(userId, row.getId(), "APPLY_LAND_FAIL", trimTo(String.valueOf(e.getMessage()), 300));
            return "招呼语已发送，但投递记录没有写进去：" + trimTo(e.getMessage(), 120)
                    + "。可对该条重新执行对账补记。";
        }
    }

    private static String describeLanding(AiLandingResult result) {
        if (result == null) {
            return "no-result";
        }
        AiApplicationResult app = result.getApplication();
        return "jobId=" + result.getJobId() + "；jobCreated=" + result.isJobCreated()
                + "；applicationId=" + (app == null ? null : app.getApplicationId())
                + "；created=" + (app == null ? null : app.isCreated())
                + "；statusBefore=" + (app == null ? null : app.getStatusBefore());
    }

    // ==================== 内部工具 ====================

    private static LocalDateTime parseReceiptTime(String value) {
        if (value == null) {
            return null;
        }
        try {
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private ApplyQueue requireOwned(Long userId, Long id) {
        if (id == null) {
            throw new IllegalArgumentException("队列记录 id 不能为空");
        }
        ApplyQueue row = queueMapper.selectById(id);
        if (row == null) {
            throw new IllegalArgumentException("队列记录不存在：id=" + id);
        }
        if (!userId.equals(row.getUserId())) {
            throw new IllegalArgumentException("无权操作他人的投递队列");
        }
        return row;
    }

    private List<String> loadResumeSkillNames(ResumeDTO resume) {
        if (resume == null || resume.getId() == null) {
            return Collections.emptyList();
        }
        List<String> names = new ArrayList<>();
        for (var row : scoringDataMapper.selectResumeSkills(resume.getId())) {
            if (row != null && hasText(row.getSkillName())) {
                names.add(row.getSkillName());
            }
        }
        return names;
    }

    private ResumeDTO selectedResume(Long userId, Long resumeId) {
        ResumeDTO resume = queueMapper.selectOwnedResume(userId, resumeId);
        if (resume == null) {
            throw new IllegalArgumentException("所选简历不存在或尚未解析，请重新选择");
        }
        return resume;
    }

    private void associateJob(ApplyQueue row, Long jobId) {
        if (!jobId.equals(row.getJobId())) {
            queueMapper.associateJob(row.getUserId(), row.getId(), jobId);
            row.setJobId(jobId);
        }
    }

    private List<ApplyQueueView> resolveJobsForViews(List<ApplyQueue> rows) {
        List<String> postings = rows.stream().map(row -> bossPosting(row.getJobUrl()))
                .filter(Objects::nonNull).distinct().toList();
        Map<String, List<Long>> idsByPosting = new HashMap<>();
        if (!postings.isEmpty()) {
            for (JobDetailDTO job : queueMapper.selectLocalPostings(postings)) {
                idsByPosting.computeIfAbsent(bossPosting(job.getSourceUrl()), ignored -> new ArrayList<>())
                        .add(job.getId());
            }
        }
        return rows.stream().map(row -> {
            List<Long> ids = idsByPosting.getOrDefault(bossPosting(row.getJobUrl()), Collections.emptyList());
            Long jobId = ids.contains(row.getJobId()) ? row.getJobId() : (ids.isEmpty() ? null : ids.get(0));
            return toView(row, jobId);
        }).toList();
    }

    private Long verifiedJobId(ApplyQueue row) {
        String posting = bossPosting(row.getJobUrl());
        if (posting == null) {
            return null;
        }
        if (row.getJobId() != null) {
            JobDetailDTO related = queueMapper.selectLocalJob(row.getJobId());
            if (related != null && posting.equals(bossPosting(related.getSourceUrl()))) {
                return row.getJobId();
            }
        }
        return queueMapper.findLocalJobId(posting);
    }

    /** BOSS 链接归一化只有一份实现（{@link BossPostings}）；T229 起这里只做委托，调用点不变。 */
    private static String bossPosting(String link) {
        return BossPostings.normalize(link);
    }

    /**
     * 岗位没有原始链接时用稳定合成键，避开 MySQL 唯一键允许多 NULL 的坑
     * —— 否则同一条无链接岗位每次检索都会重复入队。
     */
    private static String resolveJobUrl(CollectorJobItem job) {
        if (hasText(job.getSourceUrl())) {
            return trimTo(job.getSourceUrl(), 512);
        }
        String seed = job.getTitle() + "|" + job.getCompany() + "|" + job.getCity()
                + "|" + job.getPlatformJobId();
        return "synthetic:" + UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8));
    }

    private static String templateGreeting(ApplyQueue row) {
        String title = hasText(row.getTitle()) ? row.getTitle().trim() : "这个岗位";
        List<String> hits = splitSkills(row.getHitSkills());
        // T230：对方先来找的我，开头不该再是"我对贵岗位很感兴趣"那种冷启动口气。
        // 只换开场白，不声称任何系统没做的事（比如"简历已发" —— 发简历是另一个动作）。
        String opener = INBOUND.equals(row.getSource())
                ? "您好，感谢联系。我对" + title + "岗位很感兴趣。"
                : "你好，我对" + title + "岗位很感兴趣。";
        if (hits.isEmpty()) {
            return opener + (INBOUND.equals(row.getSource())
                    ? "方便的话我们进一步沟通，我可以详细介绍自己的经历。"
                    : "希望能有机会进一步沟通，了解岗位的具体职责和要求，也方便的话我会介绍自己的经历。");
        }
        return opener + "我的经历涉及" + String.join("、", hits.subList(0, Math.min(3, hits.size())))
                + "，与岗位要求有一定契合，希望能进一步沟通，了解岗位的具体情况。";
    }

    private void record(Long userId, Long queueId, String action, String detail) {
        try {
            ApplyActionLog logRow = new ApplyActionLog();
            logRow.setUserId(userId);
            logRow.setQueueId(queueId);
            logRow.setAction(action);
            logRow.setDetail(trimTo(detail, 500));
            actionLogMapper.insert(logRow);
        } catch (Exception e) {
            // 留痕失败不能把主流程带崩（用户已经点完确认了），但要留下可排查的日志。
            log.warn("T221 操作留痕写入失败：userId={}, queueId={}, action={}", userId, queueId, action, e);
        }
    }

    private static ApplyQueueView toView(ApplyQueue row) {
        return toView(row, row.getJobId());
    }

    private static ApplyQueueView toView(ApplyQueue row, Long jobId) {
        ApplyQueueView view = new ApplyQueueView();
        view.setId(row.getId());
        view.setTitle(row.getTitle());
        view.setCompany(row.getCompany());
        view.setCity(row.getCity());
        view.setSalary(row.getSalary());
        view.setScore(row.getScore());
        view.setReason(row.getReason());
        view.setHitSkills(splitSkills(row.getHitSkills()));
        view.setMissSkills(splitSkills(row.getMissSkills()));
        // T230：未评分行照样把数字带回去（前端不展示它当分数），但 scored=false 明确说"这不是评估结果"。
        view.setScored(ApplyQueueScorer.isScored(row.getReason(), view.getHitSkills(), view.getMissSkills()));
        view.setSource(row.getSource() == null ? SEARCH : row.getSource());
        view.setInboundSummary(row.getInboundSummary());
        view.setStatus(row.getStatus());
        view.setGreeting(row.getGreeting());
        view.setJobUrl(row.getJobUrl());
        view.setSentAt(row.getSentAt());
        view.setFailReason(row.getFailReason());
        view.setJobId(jobId);
        ApplyQueueScoreDetail detail = ApplyQueueScorer.parseScoreDetail(row.getReason());
        view.setScoreDetail(detail);
        return view;
    }

    private static List<String> splitSkills(String joined) {
        if (!hasText(joined)) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<>();
        for (String part : Arrays.asList(joined.split("[,，、]"))) {
            if (hasText(part)) {
                out.add(part.trim());
            }
        }
        return out;
    }

    private static String join(List<String> values) {
        return values == null || values.isEmpty() ? null : String.join(",", values);
    }

    private static String trimTo(String value, int max) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        return v.length() <= max ? v : v.substring(0, max);
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
