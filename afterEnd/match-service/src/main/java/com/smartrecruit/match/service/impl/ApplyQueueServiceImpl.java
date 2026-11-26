package com.smartrecruit.match.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.match.client.CollectorApplyClient;
import com.smartrecruit.match.client.CollectorJobItem;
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
import com.smartrecruit.match.support.GreetingFingerprint;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.net.URI;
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
import java.util.regex.Pattern;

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

    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 50;
    private static final int MAX_GREETING_CHARS = 120;
    private static final String BOSS_HOST = "www.zhipin.com";
    private static final Pattern BOSS_JOB_PATH = Pattern.compile("/job_detail/[A-Za-z0-9_~-]+[.]html");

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
    public ApplyQueuePage list(Long userId, String status, String batchId, int page, int size) {
        int p = Math.max(1, page);
        int s = size < 1 ? 20 : Math.min(size, 100);
        String statusFilter = emptyToNull(status);
        String batchIdFilter = emptyToNull(batchId);
        LambdaQueryWrapper<ApplyQueue> query = new LambdaQueryWrapper<ApplyQueue>()
                .eq(ApplyQueue::getUserId, userId)
                .eq(StringUtils.hasLength(statusFilter), ApplyQueue::getStatus, statusFilter)
                .eq(StringUtils.hasLength(batchIdFilter), ApplyQueue::getBatchId, batchIdFilter)
                .orderByDesc(ApplyQueue::getScore, ApplyQueue::getCreatedAt, ApplyQueue::getId);
        Page<ApplyQueue> rows = queueMapper.selectPage(new Page<>(p, s), query);
        ApplyQueuePage result = new ApplyQueuePage();
        result.setRecords(resolveJobsForViews(rows.getRecords()));
        result.setTotal(rows.getTotal());
        result.setPage(p);
        result.setSize(s);
        return result;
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
        return stats;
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
        response.setNote("该岗位尚未命中系统内岗位，已用命中技能生成中性招呼语；可以直接修改后再发送。");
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

        // 闸门 4（T222 ②）：请求体自洽 —— greetingHash 必须就是 greeting 的 SHA-256。
        // 这一步挡的是"文本在传输/组装环节被改了但指纹没跟着改"（前端 bug、手写脚本、
        // 中间代理改写 body），与闸门 5 的"文本和库里那份不一样"是两件事，都要有。
        if (!GreetingFingerprint.matches(snapshot, snapshotHash)) {
            throw new IllegalArgumentException("文案指纹与文案不一致，请重新打开确认弹窗后再发送");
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
        ApplyQueueView view = toView(row, verifiedJobId(row));
        view.setSendNote(sendNote);
        return view;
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

    private static String bossPosting(String link) {
        if (!hasText(link)) {
            return null;
        }
        try {
            URI uri = URI.create(link.strip());
            String path = uri.getRawPath();
            if ("https".equals(uri.getScheme()) && BOSS_HOST.equals(uri.getRawAuthority())
                    && path != null && BOSS_JOB_PATH.matcher(path).matches()) {
                return "https://" + BOSS_HOST + path;
            }
        } catch (IllegalArgumentException ignored) {
            // 链接格式无法校验时保持未关联。
        }
        return null;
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
        if (hits.isEmpty()) {
            return "你好，我对" + title + "岗位很感兴趣。希望能有机会进一步沟通，"
                    + "了解岗位的具体职责和要求，也方便的话我会介绍自己的经历。";
        }
        return "你好，我对" + title + "岗位很感兴趣。我的经历涉及" + String.join("、", hits.subList(0, Math.min(3, hits.size())))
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
