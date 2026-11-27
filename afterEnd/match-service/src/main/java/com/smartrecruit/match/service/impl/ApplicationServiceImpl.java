package com.smartrecruit.match.service.impl;

import com.smartrecruit.common.enums.ApplicationSource;
import com.smartrecruit.common.enums.ApplicationStatus;
import com.smartrecruit.match.dto.AiLandingResult;
import com.smartrecruit.match.dto.ApplicationCreateRequest;
import com.smartrecruit.match.dto.ApplicationHealthReport;
import com.smartrecruit.match.dto.ApplicationStatusUpdateRequest;
import com.smartrecruit.match.dto.ApplicationView;
import com.smartrecruit.match.entity.Application;
import com.smartrecruit.match.mapper.ApplicationMapper;
import com.smartrecruit.match.service.ApplicationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 投递流水线实现（T16/P3）。
 *
 * <p>三个设计决定，都是刻意的：
 *
 * <ol>
 *   <li><b>校验失败一律抛 {@link IllegalArgumentException}。</b>
 *       项目的 {@code GlobalExceptionHandler} 已经把它映射成 {@code code=400 + 原始消息}，
 *       所以"已拒绝不能改成面试中"这种拒绝会带着人能读懂的原因回到前端。
 *       这里不新造异常类型，是为了不在 common 里再加一层异常体系。</li>
 *   <li><b>去重分三层，各管一段。</b>
 *       ①先查后插拦"手快点了两次"（给出投递ID和当前状态，人能看懂）；
 *       ②唯一键 {@code uk_user_job (user_id, job_id)} 拦"两个请求同时到"（T223 加的，
 *         先查后插在并发下会同时通过，只有 DB 约束能真正串行化）；
 *       ③健康检查扫"已经存在的重复"（历史数据 / 绕过接口直接写库）。
 *       三者防的是不同的事，缺一层就有一段窗口没人管。</li>
 *   <li><b>状态码不写进 SQL。</b>非法值的判定全部走 {@code ApplicationStatus.isValid}，
 *       只有一处定义；SQL 里出现 {@code 'PENDING'} 这种字面量就是第二处，迟早会不一致。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApplicationServiceImpl implements ApplicationService {

    /**
     * 多少天没动算"卡住"。
     *
     * <p>14 天的来历：校招/社招的常规反馈周期普遍在 1–2 周，超过两周没有任何动静，
     * 现实中基本等于石沉大海，这时候提醒用户"该催一下或者放弃了"才有价值。
     * 阈值只在健康检查里用得到，所以放在实现类而不是 common。
     */
    public static final int STALE_THRESHOLD_DAYS = 14;

    private final ApplicationMapper applicationMapper;
    /** T229：AI 找岗发送成功后的落库（岗位 + 投递记录，同事务）。 */
    private final AiApplicationLandingService aiLanding;

    @Override
    public List<ApplicationView> list(Long userId, String statusFilter) {
        ApplicationStatus filter = null;
        if (statusFilter != null && !statusFilter.isBlank()) {
            filter = ApplicationStatus.of(statusFilter);
            if (filter == null) {
                throw new IllegalArgumentException("状态筛选值不合法：" + statusFilter
                        + "；只允许 " + ApplicationStatus.ordered().stream()
                        .map(ApplicationStatus::getLabel).collect(Collectors.joining(" / ")));
            }
        }
        List<ApplicationView> views = applicationMapper.selectViewsByUserId(userId);
        if (views == null) {
            return new ArrayList<>();
        }
        ApplicationStatus finalFilter = filter;
        return views.stream()
                .filter(v -> finalFilter == null || finalFilter.getCode().equals(v.getStatus()))
                .map(this::decorate)
                .collect(Collectors.toList());
    }

    @Override
    public ApplicationView create(Long userId, ApplicationCreateRequest request) {
        return createOrFind(userId, request, false);
    }

    @Override
    public ApplicationView track(Long userId, ApplicationCreateRequest request) {
        return createOrFind(userId, request, true);
    }

    private ApplicationView createOrFind(Long userId, ApplicationCreateRequest request, boolean reuseExisting) {
        if (request == null || request.getJobId() == null) {
            throw new IllegalArgumentException("jobId 不能为空");
        }
        if (applicationMapper.countJob(request.getJobId()) == 0) {
            throw new IllegalArgumentException("岗位不存在：jobId=" + request.getJobId());
        }
        Long matchId = request.getMatchId();
        if (reuseExisting && matchId != null && !applicationMapper.ownsMatch(userId, request.getJobId(), matchId)) {
            throw new IllegalArgumentException("匹配记录与当前用户或岗位不一致");
        }

        // ---- 去重第一层：同岗位已在线内，直接拒绝并告诉用户在改哪一条 ----
        List<Application> existing = applicationMapper.selectByUserAndJob(userId, request.getJobId());
        if (existing != null && !existing.isEmpty()) {
            if (reuseExisting) {
                return trackedView(existing.get(0), matchId);
            }
            throw alreadyInPipeline(existing.get(0));
        }

        ApplicationStatus status = reuseExisting ? ApplicationStatus.PENDING : resolveInitialStatus(request.getStatus());
        ApplicationSource source = resolveSource(request.getSource());

        Application app = new Application();
        app.setUserId(userId);
        app.setJobId(request.getJobId());
        app.setMatchId(matchId);
        app.setStatus(status.getCode());
        app.setSource(source.getCode());
        app.setNote(request.getNote());
        LocalDateTime now = LocalDateTime.now();
        app.setStatusChangedAt(now);
        // 起点不是"待投递"，说明本来就已经投出去了（补记），投出时间按现在算；
        // 起点是 PENDING 时保持 null —— "还没投"必须能看得出来。
        app.setAppliedAt(status == ApplicationStatus.PENDING ? null : now);

        // ---- 去重第二层：唯一键 uk_user_job (user_id, job_id) 兜住并发 ----
        // 上面的先查后插在并发下会同时通过（两个请求都在对方插入前查到了"没有"），
        // 只有 DB 的唯一键能真正串行化。冲突时**不冒 500**：回查那一条，
        // 抛出与串行重复完全相同的 400 提示（同一句话、同一个投递ID）。
        try {
            applicationMapper.insert(app);
        } catch (DuplicateKeyException e) {
            List<Application> conflicted = applicationMapper.selectByUserAndJob(userId, request.getJobId());
            if (conflicted == null || conflicted.isEmpty()) {
                // 冲突但不是"同用户同岗位"：说明撞的是别的约束，如实抛给上层，不要误报"已存在"
                throw e;
            }
            if (reuseExisting) {
                return trackedView(conflicted.get(0), matchId);
            }
            log.info("并发投递被唯一键拦下：userId={} jobId={}，返回与串行重复一致的提示（T223）",
                    userId, request.getJobId());
            throw alreadyInPipeline(conflicted.get(0));
        }
        log.info("投递入线：userId={} jobId={} applicationId={} status={} source={}",
                userId, app.getJobId(), app.getId(), status.getCode(), source.getCode());
        return decorate(applicationMapper.selectViewById(app.getId()));
    }

    private ApplicationView trackedView(Application app, Long matchId) {
        if (matchId != null && app.getMatchId() == null) {
            applicationMapper.linkMatch(app.getId(), app.getUserId(), matchId);
        }
        return decorate(applicationMapper.selectViewById(app.getId()));
    }

    /**
     * T229：AI 找岗发送成功后的落库入口。全部逻辑在 {@link AiApplicationLandingService} 的
     * 一个事务里（校验 SENT → 岗位落库 → 回填队列 job_id → upsert 投递记录），
     * 这里只做转发 —— 规则与幂等语义见接口注释。
     */
    @Override
    public AiLandingResult landSentApplication(Long userId, Long queueId, boolean alreadySent) {
        return aiLanding.landSent(userId, queueId, alreadySent);
    }

    @Override
    public ApplicationView changeStatus(Long userId, Long applicationId,
                                        ApplicationStatusUpdateRequest request) {
        if (applicationId == null) {
            throw new IllegalArgumentException("applicationId 不能为空");
        }
        if (request == null || request.getStatus() == null || request.getStatus().isBlank()) {
            throw new IllegalArgumentException("status 不能为空；合法取值：" + String.join(", ", ApplicationStatus.codes()));
        }

        Application app = applicationMapper.selectById(applicationId);
        if (app == null) {
            throw new IllegalArgumentException("投递记录不存在：id=" + applicationId);
        }
        if (!userId.equals(app.getUserId())) {
            throw new IllegalArgumentException("无权修改他人的投递记录");
        }

        ApplicationStatus current = ApplicationStatus.of(app.getStatus());
        if (current == null) {
            // 库里已经是个非法值。这时候不猜、不兜底：先让人把它修对，
            // 否则"非法值也能顺着状态机走"会把数据越弄越乱。
            throw new IllegalArgumentException("该投递当前状态值非法（" + app.getStatus()
                    + "），请先修正数据再切换状态");
        }
        ApplicationStatus target = ApplicationStatus.of(request.getStatus());
        if (target == null) {
            throw new IllegalArgumentException("目标状态不合法：" + request.getStatus()
                    + "；合法取值：" + String.join(", ", ApplicationStatus.codes()));
        }
        if (!current.canTransitTo(target)) {
            throw new IllegalArgumentException("状态迁移被拒绝：" + current.rejectReason(target));
        }

        boolean changed = current != target;
        app.setStatus(target.getCode());
        if (changed) {
            app.setStatusChangedAt(LocalDateTime.now());
            // 从"待投递"第一次走出去，就是真正投出去的时刻。
            if (current == ApplicationStatus.PENDING && app.getAppliedAt() == null) {
                app.setAppliedAt(app.getStatusChangedAt());
            }
        }
        if (request.getNote() != null) {
            app.setNote(request.getNote());
        }
        applicationMapper.updateById(app);

        if (changed) {
            log.info("投递状态变更：applicationId={} {} -> {}（userId={}）",
                    applicationId, current.getCode(), target.getCode(), userId);
        }
        return decorate(applicationMapper.selectViewById(applicationId));
    }

    @Override
    public void delete(Long userId, Long applicationId) {
        Application app = applicationMapper.selectById(applicationId);
        if (app == null) {
            throw new IllegalArgumentException("投递记录不存在：id=" + applicationId);
        }
        if (!userId.equals(app.getUserId())) {
            throw new IllegalArgumentException("无权删除他人的投递记录");
        }
        applicationMapper.deleteById(applicationId);
        log.info("投递出线：applicationId={}（userId={}）", applicationId, userId);
    }

    @Override
    public ApplicationHealthReport health(Long userId) {
        ApplicationHealthReport report = new ApplicationHealthReport();
        report.setCheckedAt(LocalDateTime.now());
        report.setUserId(userId);
        report.setStaleThresholdDays(STALE_THRESHOLD_DAYS);

        List<Application> rows = applicationMapper.selectAllByUserId(userId);
        if (rows == null) {
            rows = new ArrayList<>();
        }
        report.setTotal(rows.size());

        // 岗位标题只在报告里用一次，按 jobId 去查一遍即可；不为了几条报告去 join。
        Map<Long, String> titleByJob = new LinkedHashMap<>();

        LocalDateTime now = LocalDateTime.now();

        // ---------- 1. 同岗位重复投递 ----------
        Map<Long, List<Application>> byJob = new LinkedHashMap<>();
        for (Application row : rows) {
            byJob.computeIfAbsent(row.getJobId(), k -> new ArrayList<>()).add(row);
        }
        for (Map.Entry<Long, List<Application>> entry : byJob.entrySet()) {
            List<Application> group = entry.getValue();
            if (group.size() <= 1) {
                continue;
            }
            ApplicationHealthReport.DuplicateGroup dup = new ApplicationHealthReport.DuplicateGroup();
            dup.setJobId(entry.getKey());
            dup.setJobTitle(titleByJob.computeIfAbsent(entry.getKey(), this::jobTitleOf));
            dup.setOccurrences(group.size());
            for (Application item : group) {
                dup.getApplicationIds().add(item.getId());
                dup.getStatuses().add(item.getStatus());
            }
            report.getDuplicates().add(dup);
        }
        report.setDuplicateCount(report.getDuplicates().size());

        // ---------- 2. 状态非法值 ----------
        for (Application row : rows) {
            if (ApplicationStatus.isValid(row.getStatus())) {
                continue;
            }
            ApplicationHealthReport.IllegalStatusRow illegal = new ApplicationHealthReport.IllegalStatusRow();
            illegal.setApplicationId(row.getId());
            illegal.setJobId(row.getJobId());
            illegal.setStatus(row.getStatus());
            report.getIllegalStatuses().add(illegal);
        }
        report.setIllegalStatusCount(report.getIllegalStatuses().size());

        // ---------- 3. 长时间无更新 ----------
        for (Application row : rows) {
            ApplicationStatus status = ApplicationStatus.of(row.getStatus());
            // 状态本身就非法的行不在这里报（上面那段已经报了），
            // 而且"它卡了多久"也说不清 —— 一个 bug 只报一次。
            if (status == null) {
                continue;
            }
            // 终态不算"卡住"：两个月前拿到的 offer 不是问题，不需要被催。
            if (status.isTerminal()) {
                continue;
            }
            LocalDateTime changedAt = row.getStatusChangedAt() != null
                    ? row.getStatusChangedAt() : row.getCreatedAt();
            if (changedAt == null) {
                continue;
            }
            long days = ChronoUnit.DAYS.between(changedAt, now);
            if (days <= STALE_THRESHOLD_DAYS) {
                continue;
            }
            ApplicationHealthReport.StaleRow stale = new ApplicationHealthReport.StaleRow();
            stale.setApplicationId(row.getId());
            stale.setJobId(row.getJobId());
            stale.setJobTitle(titleByJob.computeIfAbsent(row.getJobId(), this::jobTitleOf));
            stale.setStatus(status.getCode());
            stale.setStatusLabel(status.getLabel());
            stale.setStatusChangedAt(changedAt);
            stale.setDaysSinceUpdate(days);
            report.getStale().add(stale);
        }
        report.setStaleCount(report.getStale().size());

        // ---------- 4. 时间线倒置 ----------
        // 两个字段分别统计、分别列明细，避免把“状态变更倒置”和“实际投递倒置”混成一个数。
        for (Application row : rows) {
            if (row.getCreatedAt() == null) {
                continue;
            }
            if (row.getStatusChangedAt() != null && row.getStatusChangedAt().isBefore(row.getCreatedAt())) {
                report.getChangedBeforeCreated().add(timestampOrderRow(
                        row, titleByJob, "STATUS_CHANGED_BEFORE_CREATED", "状态变更时间早于创建时间",
                        row.getStatusChangedAt()));
            }
            if (row.getAppliedAt() != null && row.getAppliedAt().isBefore(row.getCreatedAt())) {
                report.getAppliedBeforeCreated().add(timestampOrderRow(
                        row, titleByJob, "APPLIED_BEFORE_CREATED", "实际投递时间早于创建时间",
                        row.getAppliedAt()));
            }
        }
        report.setChangedBeforeCreatedCount(report.getChangedBeforeCreated().size());
        report.setAppliedBeforeCreatedCount(report.getAppliedBeforeCreated().size());

        report.setHealthy(report.getDuplicateCount() == 0
                && report.getIllegalStatusCount() == 0
                && report.getStaleCount() == 0
                && report.getChangedBeforeCreatedCount() == 0
                && report.getAppliedBeforeCreatedCount() == 0);
        report.setSummary(buildSummary(report));
        return report;
    }

    // ============================ 内部工具 ============================

    /**
     * "同岗位已在流水线中"的唯一措辞（T223）。
     *
     * <p>串行重复（先查命中）与并发重复（唯一键冲突）必须给出**逐字相同**的结果 ——
     * 用户/前端无法区分自己是"手快点了两次"还是"真的并发"，也不该区分。
     * 措辞只有这一处，改文案时两条路径一起变。
     */
    private static IllegalArgumentException alreadyInPipeline(Application existing) {
        ApplicationStatus currentStatus = ApplicationStatus.of(existing.getStatus());
        return new IllegalArgumentException("该岗位已在投递流水线中（投递ID=" + existing.getId()
                + "，当前状态=" + (currentStatus == null ? existing.getStatus() : currentStatus.getLabel())
                + "）。请直接改那条的状态，不要重复添加。");
    }

    private ApplicationHealthReport.TimestampOrderRow timestampOrderRow(
            Application row, Map<Long, String> titleByJob, String issueType, String issueLabel,
            LocalDateTime earlierAt) {
        ApplicationStatus status = ApplicationStatus.of(row.getStatus());
        ApplicationHealthReport.TimestampOrderRow detail = new ApplicationHealthReport.TimestampOrderRow();
        detail.setIssueType(issueType);
        detail.setIssueLabel(issueLabel);
        detail.setApplicationId(row.getId());
        detail.setJobId(row.getJobId());
        detail.setJobTitle(titleByJob.computeIfAbsent(row.getJobId(), this::jobTitleOf));
        detail.setStatus(row.getStatus());
        detail.setStatusLabel(status == null ? "未知状态（" + row.getStatus() + "）" : status.getLabel());
        detail.setCreatedAt(row.getCreatedAt());
        detail.setAppliedAt(row.getAppliedAt());
        detail.setStatusChangedAt(row.getStatusChangedAt());
        detail.setDaysBeforeCreated(Math.max(0, ChronoUnit.DAYS.between(earlierAt, row.getCreatedAt())));
        return detail;
    }

    /** 岗位标题（健康检查报告里要显示"是哪一条卡住了"）。拿不到就给空串，不让报告整体失败。 */
    private String jobTitleOf(Long jobId) {
        String title = applicationMapper.selectJobTitle(jobId);
        return title == null ? "" : title;
    }

    private static String buildSummary(ApplicationHealthReport report) {
        if (report.isHealthy()) {
            return "流水线健康：共 " + report.getTotal() + " 条投递，无重复、无非法状态、无超 "
                    + report.getStaleThresholdDays() + " 天未更新的记录，时间线顺序正常。";
        }
        List<String> problems = new ArrayList<>();
        if (report.getDuplicateCount() > 0) {
            problems.add("同岗位重复投递 " + report.getDuplicateCount() + " 组");
        }
        if (report.getIllegalStatusCount() > 0) {
            problems.add("状态非法值 " + report.getIllegalStatusCount() + " 条");
        }
        if (report.getStaleCount() > 0) {
            problems.add("超 " + report.getStaleThresholdDays() + " 天无更新 " + report.getStaleCount() + " 条");
        }
        if (report.getChangedBeforeCreatedCount() > 0) {
            problems.add("状态变更时间早于创建时间 " + report.getChangedBeforeCreatedCount() + " 条");
        }
        if (report.getAppliedBeforeCreatedCount() > 0) {
            problems.add("实际投递时间早于创建时间 " + report.getAppliedBeforeCreatedCount() + " 条");
        }
        return "共 " + report.getTotal() + " 条投递，发现问题：" + String.join("；", problems) + "。";
    }

    private static ApplicationStatus resolveInitialStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return ApplicationStatus.PENDING;
        }
        ApplicationStatus status = ApplicationStatus.of(raw);
        if (status == null) {
            throw new IllegalArgumentException("初始状态不合法：" + raw
                    + "；合法取值：" + String.join(", ", ApplicationStatus.codes()));
        }
        return status;
    }

    private static ApplicationSource resolveSource(String raw) {
        if (raw == null || raw.isBlank()) {
            return ApplicationSource.defaultSource();
        }
        ApplicationSource source = ApplicationSource.of(raw);
        if (source == ApplicationSource.AI) {
            // T229：AI 这个来源代表"招呼语真的经采集端发出去了"，只能由发送成功后的自动落库写入。
            // 手动补记时选它，会往"AI 挑的岗位是不是更容易进面试"这个指标里掺假数据。
            throw new IllegalArgumentException("来源「AI 投递」不能手动选择：它只由 AI 找岗发送成功后自动记录"
                    + "；手动可选：" + ApplicationSource.manualSources().stream()
                    .map(ApplicationSource::getCode).collect(Collectors.joining(", ")));
        }
        if (source == null) {
            // 列"合法取值"时同样不含 AI —— 否则报错里写着"AI 合法"，照着传又会被上面那条拒绝。
            throw new IllegalArgumentException("来源渠道不合法：" + raw
                    + "；合法取值：" + ApplicationSource.manualSources().stream()
                    .map(ApplicationSource::getCode).collect(Collectors.joining(", ")));
        }
        return source;
    }

    /** 把库里存的码翻译成前端能直接用的展示信息（含"下一步能点哪些按钮"）。 */
    private ApplicationView decorate(ApplicationView view) {
        if (view == null) {
            return null;
        }
        ApplicationStatus status = ApplicationStatus.of(view.getStatus());
        view.setStatusIllegal(status == null);
        if (status != null) {
            view.setStatusLabel(status.getLabel());
            view.setTerminal(status.isTerminal());
            view.setNextStates(status.nextStates().stream()
                    .map(ApplicationStatus::getCode)
                    .collect(Collectors.toList()));
        } else {
            view.setStatusLabel("未知状态（" + view.getStatus() + "）");
            view.setTerminal(false);
            view.setNextStates(new ArrayList<>());
        }
        ApplicationSource source = ApplicationSource.of(view.getSource());
        view.setSourceLabel(source == null ? view.getSource() : source.getLabel());

        LocalDateTime changedAt = view.getStatusChangedAt() != null
                ? view.getStatusChangedAt() : view.getCreatedAt();
        view.setDaysSinceUpdate(changedAt == null ? 0
                : Math.max(0, ChronoUnit.DAYS.between(changedAt, LocalDateTime.now())));
        return view;
    }
}
