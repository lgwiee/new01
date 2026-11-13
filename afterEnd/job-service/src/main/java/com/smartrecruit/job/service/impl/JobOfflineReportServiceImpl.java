package com.smartrecruit.job.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.common.enums.NotificationType;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.job.dto.OfflineReportResponse;
import com.smartrecruit.job.dto.OfflineReportRow;
import com.smartrecruit.job.dto.OfflineReportStatsResponse;
import com.smartrecruit.job.dto.OfflineReportStatusResponse;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.entity.JobOfflineReport;
import com.smartrecruit.job.entity.UserReportStat;
import com.smartrecruit.job.exception.OfflineReportException;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobOfflineReportMapper;
import com.smartrecruit.job.mapper.NotificationMapper;
import com.smartrecruit.job.mapper.UserReportStatMapper;
import com.smartrecruit.job.report.OfflineReportConstants;
import com.smartrecruit.job.service.JobOfflineReportService;
import com.smartrecruit.job.service.JobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * 岗位下架标注的实现（T107）。
 *
 * <p>三处最容易踩的坑，写在最前面（改这个类之前先看）：
 * <ol>
 *   <li><b>幂等靠唯一键，不靠"先查再插"</b>：{@code uk_job_user} 是唯一保证，
 *       {@code DuplicateKeyException} 必须被接住并翻译成"这条已经标过了"，
 *       而不是冒成 500；</li>
 *   <li><b>限额靠明细表计数，不靠统计表自增</b>：{@code user_report_stat.report_count}
 *       是缓存，真相是 {@code job_offline_report} 里今天的行数。两者不一致时以明细为准并回写 ——
 *       这样手工造数（验收时直接插明细）也能立刻影响限额，不会出现"造了数但限额不认"；</li>
 *   <li><b>恶意连续天数靠 {@code reviewed_at} 的 DATE 去重</b>：同一天被驳回两次只算一天，
 *       中间断一天就清零（{@link #countMaliciousStreak}）。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JobOfflineReportServiceImpl implements JobOfflineReportService {

    private final JobOfflineReportMapper reportMapper;
    private final UserReportStatMapper statMapper;
    private final JobMapper jobMapper;
    /**
     * 站内通知写入。与 {@code JobServiceImpl} 同样的取舍：直连共享库的 {@code notification} 表。
     * 理由见 {@link NotificationMapper} 的类注释（job-service 引不了 loadbalancer，
     * 用 Feign 调 match-service 会启动即失败）。
     */
    private final NotificationMapper notificationMapper;
    /**
     * 复用 T102 的上下线逻辑（{@code updateStatus}）。
     *
     * <p><b>为什么必须复用而不是自己 UPDATE job</b>：那个方法里除了改 status，
     * 还会写 {@code offline_at} / {@code offline_reason}、清空 {@code miss_count}、
     * 失效岗位缓存并 bump 推荐池版本号、给投稿人发通知。自己写一份就等于这五件事
     * 迟早漏掉一件，而漏掉的部分<b>不会报错</b>，只会表现为"下架了但推荐里还在"。
     */
    private final JobService jobService;

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    // ==================== 用户端 ====================

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OfflineReportResponse report(Long jobId, Long userId, String reason) {
        Job job = jobMapper.selectById(jobId);
        if (job == null) {
            throw new OfflineReportException(ResultCode.JOB_NOT_FOUND.getCode(),
                    "JOB_NOT_FOUND", ResultCode.JOB_NOT_FOUND.getMessage());
        }

        // ① 幂等优先：已经标过就返回既有记录。**放在封禁/限额检查之前** ——
        //    用户被封禁后回头点自己标过的岗位，看到的应该是"已标注"，而不是"你被限制了"。
        JobOfflineReport existing = findExisting(jobId, userId);
        if (existing != null) {
            return buildResponse(existing, true, userId);
        }

        // ② 已下架的岗位没有标注的意义
        if (!Integer.valueOf(1).equals(job.getStatus())) {
            throw new OfflineReportException(ResultCode.BAD_REQUEST.getCode(),
                    OfflineReportConstants.CODE_REJECTED, "该岗位已下架，无需标注");
        }

        // ③ 锁住该用户的统计行（并发下防超额），见 UserReportStatMapper#selectForUpdate
        statMapper.insertIfAbsent(userId);
        UserReportStat stat = statMapper.selectForUpdate(userId);
        LocalDateTime now = LocalDateTime.now();
        LocalDate today = now.toLocalDate();

        // ④ 封禁检查
        if (stat != null && stat.getBannedUntil() != null && stat.getBannedUntil().isAfter(now)) {
            throw new OfflineReportException(ResultCode.FORBIDDEN.getCode(),
                    OfflineReportConstants.CODE_BANNED, bannedMessage(stat.getBannedUntil()));
        }

        // ⑤ 每日限额（以明细为准，顺带自愈统计表）
        int usedToday = reportMapper.countTodayByUser(userId);
        if (usedToday >= OfflineReportConstants.DAILY_LIMIT) {
            syncCount(userId, today, usedToday);
            log.info("[T107] 标注超限：userId={}, usedToday={}", userId, usedToday);
            throw new OfflineReportException(ResultCode.TOO_MANY_REQUESTS.getCode(),
                    OfflineReportConstants.CODE_LIMIT_EXCEEDED,
                    "今日标注已达上限（" + OfflineReportConstants.DAILY_LIMIT + " 条），明天再来");
        }

        // ⑥ 落库
        JobOfflineReport report = new JobOfflineReport();
        report.setJobId(jobId);
        report.setUserId(userId);
        report.setReason(truncate(reason, OfflineReportConstants.REASON_MAX_LENGTH));
        report.setStatus(OfflineReportConstants.STATUS_PENDING);
        report.setCreatedAt(now);
        try {
            reportMapper.insert(report);
        } catch (DuplicateKeyException e) {
            // 并发重复：另一个请求刚插进去。唯一键就是幂等保证，这里把它翻成正常返回。
            JobOfflineReport again = findExisting(jobId, userId);
            if (again == null) {
                throw e; // 不是 uk_job_user 造成的，原样抛出（否则会吞掉真正的错误）
            }
            return buildResponse(again, true, userId);
        }

        syncCount(userId, today, usedToday + 1);
        log.info("[T107] 新增标注：jobId={}, userId={}, reportId={}, 今日第 {} 条",
                jobId, userId, report.getId(), usedToday + 1);

        // T193 §A/§B：标注写进去的同一个事务里，立刻补上三段通知。
        // 回执与管理员待办分开处理，理由见两个 notify 方法的注释。
        notifyReportReceived(report, hasText(job.getTitle()) ? job.getTitle() : "该岗位");
        try {
            notifyAdminsPending(report, hasText(job.getTitle()) ? job.getTitle() : "该岗位");
        } catch (Exception e) {
            // 管理员待办是"附加提醒"：它写失败不该让用户的标注整个回滚，
            // 但必须留 ERROR 日志 —— 管理员没看到角标而用户以为报过了，是最难查的偏差。
            log.error("[T193] 管理员待办通知写入失败：reportId={}", report.getId(), e);
        }
        return buildResponse(report, false, userId);
    }

    @Override
    public OfflineReportStatusResponse status(Long jobId, Long userId) {
        OfflineReportStatusResponse resp = new OfflineReportStatusResponse();

        int usedToday = reportMapper.countTodayByUser(userId);
        resp.setRemainingToday(Math.max(0, OfflineReportConstants.DAILY_LIMIT - usedToday));

        JobOfflineReport existing = findExisting(jobId, userId);
        resp.setReported(existing != null);
        if (existing != null) {
            resp.setStatus(existing.getStatus());
            resp.setReason(existing.getReason());
        }

        UserReportStat stat = statMapper.selectById(userId);
        LocalDateTime now = LocalDateTime.now();
        if (stat != null && stat.getBannedUntil() != null && stat.getBannedUntil().isAfter(now)) {
            resp.setBanned(true);
            resp.setBannedForever(isForever(stat.getBannedUntil()));
            resp.setBannedUntil(stat.getBannedUntil().format(DATE_FMT));
            resp.setMessage(bannedMessage(stat.getBannedUntil()));
        }
        return resp;
    }

    // ==================== 管理端 ====================

    @Override
    public IPage<OfflineReportRow> page(Integer status, String source, LocalDate from, LocalDate to,
                                        String keyword, int page, int size) {
        Page<OfflineReportRow> p = new Page<>(Math.max(1, page), Math.max(1, size));
        return reportMapper.selectReviewPage(p, status, blankToNull(source), from, to, blankToNull(keyword));
    }

    @Override
    public OfflineReportStatsResponse stats() {
        Map<String, Object> row = reportMapper.selectStats(OfflineReportConstants.REVIEW_NOTE_MALICIOUS);
        OfflineReportStatsResponse resp = new OfflineReportStatsResponse();
        resp.setPending(asLong(row, "pending"));
        resp.setPendingJobs(asLong(row, "pendingJobs"));
        resp.setTodayNew(asLong(row, "todayNew"));
        resp.setTodayMalicious(asLong(row, "todayMalicious"));
        resp.setBannedUsers(asLong(row, "bannedUsers"));
        return resp;
    }

    @Override
    public OfflineReportRow detail(Long reportId) {
        return reportMapper.selectReviewRow(reportId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OfflineReportRow confirmOffline(Long reportId, Long adminId, String note) {
        JobOfflineReport report = requirePending(reportId);
        LocalDateTime now = LocalDateTime.now();

        // 走 T102 的下架链路（见类注释里为什么必须复用）
        jobService.updateStatus(report.getJobId(), 0, OfflineReportConstants.OFFLINE_REASON_USER_REPORT);

        report.setStatus(OfflineReportConstants.STATUS_CONFIRMED);
        report.setReviewedBy(adminId);
        report.setReviewedAt(now);
        report.setReviewNote(truncate(
                hasText(note) ? note : OfflineReportConstants.OFFLINE_REASON_USER_REPORT,
                OfflineReportConstants.REVIEW_NOTE_MAX_LENGTH));
        reportMapper.updateById(report);

        // 同岗位其它待核实一并置为"重复忽略"：岗位已经不在列表里了，
        // 剩下的待核实没有单独处理的意义（工单 §任务4 明确要求）。
        int ignored = reportMapper.ignoreOtherPending(report.getJobId(), reportId, adminId, now,
                OfflineReportConstants.REVIEW_NOTE_DUPLICATE);
        log.info("[T107] 确认下架：reportId={}, jobId={}, adminId={}, 同岗位另 {} 条置为重复忽略",
                reportId, report.getJobId(), adminId, ignored);

        // T193 §B：核实结果回给标注人。与核实动作同事务 —— 结果通知是链路的终点，
        // 不能出现"岗位下架了、标注人什么都没收到"（这正是本工单要修的断链）。
        notifyReportAccepted(report, jobTitleOfReport(report));
        return reportMapper.selectReviewRow(reportId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OfflineReportRow reject(Long reportId, Long adminId, boolean malicious, String note) {
        JobOfflineReport report = requirePending(reportId);
        LocalDateTime now = LocalDateTime.now();

        report.setStatus(OfflineReportConstants.STATUS_REJECTED);
        report.setReviewedBy(adminId);
        report.setReviewedAt(now);
        report.setReviewNote(buildRejectNote(malicious, note));
        reportMapper.updateById(report);

        if (malicious) {
            int streak = applyMalicious(report);
            log.warn("[T107] 判定恶意：reportId={}, userId={}, 连续恶意天数={}", reportId, report.getUserId(), streak);
        }
        // T193 §B：驳回也要给结果。malicious=true 时与 T107 的惩罚通知并存：
        // 一条说"这次核实的结果与理由"，一条说"连续恶意的治理后果"，语义不重叠。
        notifyReportRejected(report, jobTitleOfReport(report));
        return reportMapper.selectReviewRow(reportId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OfflineReportRow ignore(Long reportId, Long adminId, String note) {
        JobOfflineReport report = requirePending(reportId);
        report.setStatus(OfflineReportConstants.STATUS_DUPLICATE);
        report.setReviewedBy(adminId);
        report.setReviewedAt(LocalDateTime.now());
        report.setReviewNote(truncate(
                hasText(note) ? note : OfflineReportConstants.REVIEW_NOTE_DUPLICATE,
                OfflineReportConstants.REVIEW_NOTE_MAX_LENGTH));
        reportMapper.updateById(report);
        return reportMapper.selectReviewRow(reportId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void unban(Long userId) {
        if (userId == null) {
            throw new OfflineReportException(ResultCode.BAD_REQUEST.getCode(), "BAD_REQUEST", "userId 不能为空");
        }
        int rows = statMapper.clearBan(userId);
        if (rows == 0) {
            throw new OfflineReportException(ResultCode.NOT_FOUND.getCode(), "NOT_FOUND",
                    "该用户没有标注记录，无法解除限制");
        }
        log.info("[T107] 管理员手工解除标注限制：userId={}", userId);
    }

    // ==================== 恶意治理 ====================

    /**
     * 处理一次"判定为恶意"的驳回：算连续天数 → 写统计 → 必要时发通知并封禁。
     *
     * <p><b>两条封禁通道</b>（工单 §任务2 的两句话，实现上必须都覆盖）：
     * <ol>
     *   <li>连续 3 个自然日都有恶意驳回 → 发站内提醒 + <b>当日</b>禁止标注
     *       （{@code banned_until = 今天 23:59:59}）；</li>
     *   <li>第 4 次恶意 → <b>永久</b>（{@code 9999-12-31}）。判定"第 4 次"有两种现实形态，
     *       两种都要算：连续第 4 个自然日（{@code streak >= 4}），
     *       以及"已经在当日封禁状态下又判了一次恶意"（同一天内多点几次也算再犯）。</li>
     * </ol>
     *
     * @return 本次算出的连续恶意天数（只用于日志与返回）
     */
    private int applyMalicious(JobOfflineReport report) {
        Long userId = report.getUserId();
        statMapper.insertIfAbsent(userId);
        UserReportStat stat = statMapper.selectForUpdate(userId);
        LocalDateTime now = LocalDateTime.now();

        // 注意顺序：必须在写入本次驳回<b>之后</b>读明细（调用方已 updateById），
        // 否则本次这一天不会被算进去，连续天数永远差一。
        List<LocalDate> days = reportMapper.selectMaliciousDays(userId,
                OfflineReportConstants.REVIEW_NOTE_MALICIOUS);
        int streak = countMaliciousStreak(days);

        boolean alreadyBannedToday = stat != null
                && stat.getBannedUntil() != null
                && !isForever(stat.getBannedUntil())
                && stat.getBannedUntil().isAfter(now);

        UserReportStat update = new UserReportStat();
        update.setUserId(userId);
        update.setMaliciousDays(streak);

        boolean banForever = streak >= OfflineReportConstants.MALICIOUS_BAN_DAYS
                || (alreadyBannedToday && streak >= OfflineReportConstants.MALICIOUS_NOTIFY_DAYS);
        if (banForever) {
            update.setBannedUntil(OfflineReportConstants.BANNED_FOREVER);
        } else if (streak >= OfflineReportConstants.MALICIOUS_NOTIFY_DAYS) {
            update.setBannedUntil(now.toLocalDate().atTime(LocalTime.of(23, 59, 59)));
        }
        statMapper.updateById(update);

        // 通知：第 3 次起每次恶意都留一条（幂等键的 biz_id 用 report.id，所以不会互相覆盖）。
        // 第 3 次是"提醒 + 警告"，第 4 次起是"已被限制"。
        if (streak >= OfflineReportConstants.MALICIOUS_NOTIFY_DAYS) {
            notifyMalicious(report, streak);
        }
        return streak;
    }

    private void notifyMalicious(JobOfflineReport report, int streak) {
        boolean bannedForever = streak >= OfflineReportConstants.MALICIOUS_BAN_DAYS;
        String reasonLabel = reasonLabel(report.getReason());

        String content;
        NotificationType type;
        String title;
        if (bannedForever) {
            type = NotificationType.JOB_REPORT_BANNED;
            title = type.getLabel();
            content = "你的岗位标注功能已被限制：最近连续 " + streak + " 天的标注被管理员判定为无效"
                    + "（最近一次原因：" + reasonLabel + "）。"
                    + "恶意标注会影响其他求职者的判断。如认为判定有误，请联系管理员人工核实。";
        } else {
            type = NotificationType.JOB_REPORT_MALICIOUS;
            title = type.getLabel();
            // 工单指定文案，逐字照抄（只把 xxx 换成这条标注的原因）
            content = "你最近 " + streak + " 天的岗位标注被管理员判定为无效（原因：" + reasonLabel + "）。"
                    + "恶意标注会影响其他求职者的判断，请如实标注；再次发生将限制该功能。";
        }

        try {
            notificationMapper.insertIfAbsent(report.getUserId(), type.getCode(), title,
                    truncate(content, 500), type.getBizType(), report.getId());
        } catch (Exception e) {
            // 通知失败不回滚"判定恶意"这件事：封禁是治理结果，通知只是告知手段。
            // 但要留下明确日志 —— 用户没收到提醒而管理员以为发了，是最难查的偏差。
            log.error("[T107] 恶意判定通知写入失败：userId={}, reportId={}", report.getUserId(), report.getId(), e);
        }
    }

    /**
     * 连续恶意天数：{@code days} 已按倒序去重，从最近一天往回逐日数，断开即停。
     *
     * <p>例：{@code [10-22, 10-21, 10-19]} → 2（10-20 缺，断开）；{@code [10-22]} → 1。
     */
    static int countMaliciousStreak(List<LocalDate> days) {
        if (days == null || days.isEmpty()) {
            return 0;
        }
        int streak = 1;
        LocalDate cursor = days.get(0);
        for (int i = 1; i < days.size(); i++) {
            LocalDate expected = cursor.minusDays(1);
            if (expected.equals(days.get(i))) {
                streak++;
                cursor = expected;
            } else {
                break;
            }
        }
        return streak;
    }

    // ==================== T193：通知链路（A 回执 / B 结果 / B 管理员待办） ====================

    /**
     * A：标注落库成功后立刻给标注人回执。
     *
     * <p><b>刻意不 catch</b>：与 T107 的恶意通知（那种是"附加告知"，catch 后只记日志）
     * 不同，回执是这条链路的必需环节。写失败就让整个标注事务回滚 —— 否则又会回到
     * 「job_offline_report 有行、notification 没行」这个 T193 要修的断链状态，
     * 而且客户端看到的还是"标注成功"，问题只会静默留到答辩现场。
     */
    private void notifyReportReceived(JobOfflineReport report, String jobTitle) {
        NotificationType type = NotificationType.JOB_REPORT_RECEIVED;
        String content = "已收到你对「" + jobTitle + "」的岗位标注（原因："
                + reasonLabel(report.getReason()) + "），管理员正在核实，核实结果会在这里通知你。";
        notificationMapper.insertWithLink(report.getUserId(), type.getCode(), type.getLabel(),
                truncate(content, 500), type.getBizType(), report.getId(), jobLink(report.getJobId()));
        log.info("[T193] 标注回执：reportId={}, userId={}, type={}",
                report.getId(), report.getUserId(), type.getCode());
    }

    /**
     * B：给所有 role=1 的管理员写一条待办。
     *
     * <p>用 report.id 作 biz_id ⇒ 每条新标注各占一行，未读行数就是"上次查看后新增的条数"。
     * 管理员打开核实队列时由前端把 JOB_REPORT_PENDING 标记为已读，角标归零
     * （见 {@code AdminLayout.vue}），不需要再建一张"上次查看时间"表。
     */
    private void notifyAdminsPending(JobOfflineReport report, String jobTitle) {
        List<Long> adminIds = notificationMapper.selectAdminIds();
        if (adminIds == null || adminIds.isEmpty()) {
            log.warn("[T193] 没有找到管理员账号，待办通知未生成：reportId={}", report.getId());
            return;
        }
        long pending = notificationMapper.countPendingReports();
        NotificationType type = NotificationType.JOB_REPORT_PENDING;
        String title = truncate("有 " + pending + " 条岗位标注待核实", 120);
        String content = truncate("收到一条新的岗位标注：「" + jobTitle + "」（原因："
                + reasonLabel(report.getReason()) + "）。当前共有 " + pending
                + " 条标注待核实，请到「标注核实」队列处理。", 500);
        for (Long adminId : adminIds) {
            notificationMapper.insertWithLink(adminId, type.getCode(), title, content,
                    type.getBizType(), report.getId(), "/admin/reports");
        }
        log.info("[T193] 管理员待办：reportId={}, admins={}, pending={}", report.getId(), adminIds.size(), pending);
    }

    /** B：确认下架 → 标注人收到"已成立"。带岗位标题、原因、核实说明、可点深链。 */
    private void notifyReportAccepted(JobOfflineReport report, String jobTitle) {
        NotificationType type = NotificationType.JOB_REPORT_ACCEPTED;
        String content = "你对「" + jobTitle + "」的标注已核实：该岗位已下架（标注原因："
                + reasonLabel(report.getReason()) + "；核实说明：" + reviewNoteText(report) + "）。"
                + "感谢你的反馈，可点此查看该岗位。";
        notificationMapper.insertWithLink(report.getUserId(), type.getCode(),
                "你的标注已核实：该岗位已下架", truncate(content, 500),
                type.getBizType(), report.getId(), jobLink(report.getJobId()));
        log.info("[T193] 核实结果(成立)：reportId={}, userId={}", report.getId(), report.getUserId());
    }

    /** B：驳回 → 标注人收到"未成立"，同样带理由与深链。 */
    private void notifyReportRejected(JobOfflineReport report, String jobTitle) {
        NotificationType type = NotificationType.JOB_REPORT_REJECTED;
        String content = "你对「" + jobTitle + "」的标注经核实未成立，岗位保持上线（标注原因："
                + reasonLabel(report.getReason()) + "；核实说明：" + reviewNoteText(report) + "）。"
                + "如有新的信息可重新标注，或联系管理员说明情况。";
        notificationMapper.insertWithLink(report.getUserId(), type.getCode(),
                "你的标注未成立", truncate(content, 500),
                type.getBizType(), report.getId(), jobLink(report.getJobId()));
        log.info("[T193] 核实结果(未成立)：reportId={}, userId={}", report.getId(), report.getUserId());
    }

    /** 站内深链：岗位列表读 ?open=&lt;id&gt; 会自动弹出该岗位卡片（见 router/index.js 的 T190 存根）。 */
    private static String jobLink(Long jobId) {
        return "/seeker/jobs?open=" + jobId;
    }

    private String jobTitleOfReport(JobOfflineReport report) {
        Job job = report.getJobId() == null ? null : jobMapper.selectById(report.getJobId());
        return job == null || !hasText(job.getTitle()) ? "该岗位" : job.getTitle();
    }

    private static String reviewNoteText(JobOfflineReport report) {
        return hasText(report.getReviewNote()) ? report.getReviewNote() : "未填写";
    }

    // ==================== 辅助 ====================

    private JobOfflineReport findExisting(Long jobId, Long userId) {
        return reportMapper.selectOne(new LambdaQueryWrapper<JobOfflineReport>()
                .eq(JobOfflineReport::getJobId, jobId)
                .eq(JobOfflineReport::getUserId, userId)
                .last("LIMIT 1"));
    }

    private JobOfflineReport requirePending(Long reportId) {
        JobOfflineReport report = reportId == null ? null : reportMapper.selectById(reportId);
        if (report == null) {
            throw new OfflineReportException(ResultCode.NOT_FOUND.getCode(), "NOT_FOUND", "标注记录不存在");
        }
        if (!Integer.valueOf(OfflineReportConstants.STATUS_PENDING).equals(report.getStatus())) {
            throw new OfflineReportException(ResultCode.BAD_REQUEST.getCode(), "REPORT_ALREADY_REVIEWED",
                    "该标注已核实过（当前状态：" + statusLabel(report.getStatus()) + "）");
        }
        return report;
    }

    private OfflineReportResponse buildResponse(JobOfflineReport report, boolean duplicate, Long userId) {
        int usedToday = reportMapper.countTodayByUser(userId);
        OfflineReportResponse resp = new OfflineReportResponse();
        resp.setReportId(report.getId());
        resp.setStatus(report.getStatus());
        resp.setDuplicate(duplicate);
        resp.setRemainingToday(Math.max(0, OfflineReportConstants.DAILY_LIMIT - usedToday));
        resp.setMessage(duplicate
                ? "你之前已经标注过这个岗位，正在等管理员核实"
                : "已标注，等待核实");
        return resp;
    }

    private void syncCount(Long userId, LocalDate today, int count) {
        UserReportStat update = new UserReportStat();
        update.setUserId(userId);
        update.setDay(today);
        update.setReportCount(count);
        statMapper.updateById(update);
    }

    private String buildRejectNote(boolean malicious, String note) {
        String base = malicious
                ? OfflineReportConstants.REVIEW_NOTE_MALICIOUS
                : "rejected";
        String text = hasText(note) ? base + ": " + note.trim() : base;
        return truncate(text, OfflineReportConstants.REVIEW_NOTE_MAX_LENGTH);
    }

    private String bannedMessage(LocalDateTime bannedUntil) {
        if (isForever(bannedUntil)) {
            return "因多次恶意标注，你的岗位标注功能已被限制（永久）。如需恢复，请联系管理员人工核实。";
        }
        return "你的岗位标注功能今天已被限制（连续 3 天标注被判定为无效）"
                + bannedUntil.format(DATE_FMT) + " 之后自动恢复。";
    }

    private boolean isForever(LocalDateTime bannedUntil) {
        return bannedUntil != null && bannedUntil.getYear() >= 9999;
    }

    /** 原因码 → 中文标签；不认识的值原样返回（用户可能自己写了一句话）。 */
    public static String reasonLabel(String reason) {
        if (!hasText(reason)) {
            return "未填写";
        }
        return switch (reason.trim()) {
            case "page_unreachable" -> "页面打不开";
            case "filled" -> "已招满";
            case "cancelled" -> "职位取消";
            case "other" -> "其它";
            default -> reason.trim();
        };
    }

    private String statusLabel(Integer status) {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case OfflineReportConstants.STATUS_PENDING -> "待核实";
            case OfflineReportConstants.STATUS_CONFIRMED -> "已确认下架";
            case OfflineReportConstants.STATUS_REJECTED -> "已驳回";
            case OfflineReportConstants.STATUS_DUPLICATE -> "重复忽略";
            default -> "未知(" + status + ")";
        };
    }

    private static long asLong(Map<String, Object> row, String key) {
        if (row == null) {
            return 0L;
        }
        Object value = row.get(key);
        if (value == null) {
            // MySQL 的别名大小写在不同驱动/配置下可能被改写，做一次忽略大小写的兜底查找
            for (Map.Entry<String, Object> e : row.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                    value = e.getValue();
                    break;
                }
            }
        }
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }
}
