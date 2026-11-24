package com.smartrecruit.job.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.fasterxml.jackson.core.type.TypeReference;
import com.smartrecruit.common.audit.annotation.AuditAction;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.job.company.CompanyVerification;
import com.smartrecruit.job.dto.CredibilityBatchRequest;
import com.smartrecruit.job.dto.CredibilityReportResponse;
import com.smartrecruit.job.dto.CredibilityStatsResponse;
import com.smartrecruit.job.dto.DataQualityResponse;
import com.smartrecruit.job.dto.CompanyVerifyBatchResponse;
import com.smartrecruit.job.dto.CompanyVerifyQuotaResponse;
import com.smartrecruit.job.dto.CompanyVerifyRequest;
import com.smartrecruit.job.dto.EmployerStatsResponse;
import com.smartrecruit.job.dto.FilterOptionsResponse;
import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.dto.IngestResponse;
import com.smartrecruit.job.dto.JobDetailResponse;
import com.smartrecruit.job.dto.JobListItemVO;
import com.smartrecruit.job.dto.JobListPageVO;
import com.smartrecruit.job.dto.FreshnessStatsResponse;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.dto.JobStatusRequest;
import com.smartrecruit.job.dto.JobSubmitRequest;
import com.smartrecruit.job.dto.JobSubmitResponse;
import com.smartrecruit.job.dto.OfflineReportRequest;
import com.smartrecruit.job.dto.OfflineReportResponse;
import com.smartrecruit.job.dto.OfflineReportStatusResponse;
import com.smartrecruit.job.dto.RefreshRequest;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.exception.OfflineReportException;
import com.smartrecruit.job.idempotency.IdempotencyService;
import com.smartrecruit.job.exception.SubmitRateLimitedException;
import com.smartrecruit.job.util.ProvinceCityCatalog;
import com.smartrecruit.job.util.RefreshConstants;
import com.smartrecruit.job.util.RelevanceMatcher;
import com.smartrecruit.job.service.JobIngestService;
import com.smartrecruit.job.service.JobOfflineReportService;
import com.smartrecruit.job.service.JobService;
import com.smartrecruit.job.service.JobSubmitService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Slf4j
@RestController
@RequestMapping("/api/job")
@RequiredArgsConstructor
public class JobController {

    private final JobService jobService;
    private final JobIngestService jobIngestService;
    /** T78 ④：用户投稿（与采集入库是两件事，见 JobSubmitService 的类注释）。 */
    private final JobSubmitService jobSubmitService;
    /** T107：用户标注"这个岗位已下架"（只进核实队列，不直接改岗位状态）。 */
    private final JobOfflineReportService offlineReportService;
    /** T215：POST /api/job/{jobId}/offline-report 的请求幂等（带 requestId 才生效）。 */
    private final IdempotencyService idempotency;

    /**
     * 求职端岗位列表（T91 起瘦身：返回 {@link JobListItemVO}，不含 rawText ——
     * 原先返回 IPage&lt;Job&gt; 全字段，size=50 的响应有 463KB，其中约 2/3 是列表
     * 用不到的原始平台 JSON，导致本地加载都困难）。
     *
     * <p><b>T117 起带展示层聚合</b>：{@code dedupe} 默认 true，同
     * {@code (source,title,company, city)} 的重复岗位合成一张卡；{@code total} 是卡片数、
     * {@code rawTotal} 是聚合前行数。传 {@code dedupe=false} 回到改前行为。
     *
     * <p>返回体从 {@code IPage} 换成 {@link JobListPageVO}，但
     * {@code records / total / current / size / pages} 这几个字段名与原来<b>逐字相同</b>，
     * 前端与 match-service 的 Feign DTO 都不需要改（见该 VO 的类注释）。
     *
     * <p>详情接口 {@code /detail/{id}} 仍返回全量（含 rawText / skills），不受影响 ——
     * 聚合只影响"列表里显示几张卡"，拿到的 id 永远是真实行。
     */
    @GetMapping("/list")
    public Result<JobListPageVO> searchJobs(JobQueryRequest request) {
        String reject = validateT191Filters(request);
        if (reject != null) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), reject);
        }
        // T201：非法 keywordScope 要 400，不能静默回落成 all
        //（静默回落会让调用方以为自己收紧了范围，实际结果一条没少）。
        String t201Reject = validateT201Params(request);
        if (t201Reject != null) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), t201Reject);
        }
        long t0 = System.currentTimeMillis();
        JobListPageVO jobs = jobService.searchJobs(request);
        long elapsed = System.currentTimeMillis() - t0;
        // T95 任务2：controller 段 = service 耗时；序列化（Jackson 写 JSON）在返回之后发生，
        // 其耗时 = curl 实测总耗时 − 这里的 elapsed，由 DSH 实测相减得到。
        // T117：额外打出 cards/rawTotal —— 验收要对账 total + 被合并条数 = rawTotal。
        log.info("[LIST-CTRL] dedupe={} size={} cards={} rawTotal={} service={}ms (序列化在返回之后，= curl总耗时 - 该值)",
                jobs.isDedupe(), request.getSize(), jobs.getTotal(), jobs.getRawTotal(), elapsed);
        return Result.success(jobs);
    }

    /**
     * T191：两个新参数的入参校验。
     *
     * <p><b>400 走本项目主口径</b>：HTTP 200 + body 里 {@code code=400} + 说明文案
     * （与 {@link #credibilityBatch} 的 400、以及 401/403/429 一致）。
     * 前端 axios 只在 HTTP ≥ 400 时 reject，走主口径这句说明才能原样显示给用户。
     *
     * <p>两条都是「拒绝」而不是「静默忽略」：
     * <ul>
     *   <li>非法天数若被忽略，用户以为选了「最近 14 天」，看到的却是全量；</li>
     *   <li>未知省份若被展开成空集合，SQL 不拼条件，同样会返回全量 ——
     *       「筛了个不存在的省，结果一条没少」比报错更难查。</li>
     * </ul>
     *
     * @return 错误文案；{@code null} 表示校验通过
     */
    private String validateT191Filters(JobQueryRequest request) {
        Integer days = request.getPublishedWithinDays();
        if (days != null && days != 7 && days != 14 && days != 30) {
            return "publishedWithinDays 只允许 7 / 14 / 30，收到 " + days;
        }
        String province = request.getProvince();
        if (province != null && !province.isBlank()
                && !ProvinceCityCatalog.isKnownProvince(province)) {
            return "未知省份：" + province.trim() + "（应为 34 个省级行政区全称之一，如 广东省）";
        }
        return null;
    }

    /**
     * T201：{@code keywordScope} 白名单校验。
     *
     * <p>不传 / 空串放行（Service 归一成 {@code all}，与改造前一致）。
     * 只认 {@code title / title_company / all} 三个字面量，大小写不敏感。
     *
     * @return 错误文案；{@code null} 表示校验通过
     */
    private String validateT201Params(JobQueryRequest request) {
        String scope = request.getKeywordScope();
        if (scope != null && !scope.isBlank()
                && !RelevanceMatcher.KeywordScope.isValid(scope)) {
            return "keywordScope 只允许 title / title_company / all，收到 " + scope;
        }
        return null;
    }

    /**
     * 岗位详情。
     *
     * <p><b>T78 §0-2（R4-1）收紧</b>：本接口原先是 {@code selectById} 直取，
     * <b>不看 status</b>，而 {@code /api/job/**} 只要求登录 —— 于是
     * <b>任何登录用户知道 id（自增、可枚举）就能读到未审核的投稿全文</b>。
     * 现在改为：仅当 {@code status=1} <b>或</b>调用者是管理员时才返回。
     *
     * <p><b>非管理员读 status≠1 的岗位时，返回的错误与"这条岗位根本不存在"逐字相同</b>
     * （都是 {@code JOB_NOT_FOUND} 那一句）—— 不泄露"存在但未审"这个事实，
     * 否则拿返回码的差别一探就能枚举出待审岗位。
     *
     * <p><b>管理员预览路径不破</b>：管理端 {@code JobManage.vue} 点「查看」时要能看
     * status=0 的（已下架 / 待审）岗位，所以这里显式把 role=1 作为预览通道。
     */
    @GetMapping("/detail/{jobId}")
    public Result<JobDetailResponse> getJobDetail(
            @PathVariable Long jobId,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        JobDetailResponse detail = jobService.getJobDetail(jobId, TokenAuth.isAdmin(authorization));
        return Result.success(detail);
    }

    /**
     * T78 ④-1：用户投稿岗位。<b>登录即可（非 admin）</b>。
     *
     * <p>为什么不能复用 {@code POST /api/job/ingest}：那条是 admin-only
     * （见 SecurityConfig 的规则清单）且语义是"采集端批量入库 + 直接上线"。
     * 让登录用户走它，等于把"往公开职位列表灌数据"的能力发给了所有人。
     *
     * <p>身份一律从 token 取：请求体里<b>没有</b> userId 字段（有了就等于
     * "谁投的"由调用方说了算）。匿名请求会被 {@code LoginRequiredAuthFilter}
     * 在过滤器层挡掉（真 HTTP 401），这里的 null 判断是第二道。
     */
    @PostMapping("/submit")
    public Result<JobSubmitResponse> submit(
            @RequestBody JobSubmitRequest request,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        try {
            return Result.success(jobSubmitService.submit(request, userId));
        } catch (SubmitRateLimitedException e) {
            // 只接自己那一个异常类型：429 是"我们主动拒绝受理"，不是"参数写错了"（400），
            // 也不是"服务器坏了"（500）—— 前端要按它显示"稍后再试"。
            log.warn("投稿被频控拦下：userId={}, reason={}", userId, e.getMessage());
            return Result.error(ResultCode.TOO_MANY_REQUESTS.getCode(), e.getMessage());
        }
    }

    /**
     * 筛选项字典，供求职端 JobList.vue 的城市/经验/学历筛选标签使用。
     *
     * <p>注意路径是字面量 /filter-options，与 {@code @DeleteMapping("/{jobId}")}
     * 不冲突：Spring 先按字面量匹配，且两者 HTTP method 也不同。
     */
    @GetMapping("/filter-options")
    public Result<FilterOptionsResponse> filterOptions() {
        return Result.success(jobService.filterOptions());
    }

    /**
     * 触发一次岗位采集并入库。
     * 上游是 Python 采集端（FastAPI，默认 8000 端口），单次调用约 20 秒，翻页更久。
     */
    @PostMapping("/ingest")
    public Result<IngestResponse> ingest(@RequestBody IngestRequest request) {
        log.info("收到采集请求: query={}, city={}, pages={}, count={}",
                request.getQuery(), request.getCity(), request.getPages(), request.getCount());
        IngestResponse response = jobIngestService.ingest(request);
        return Result.success(response);
    }

    // ==================== 管理端 ====================

    /**
     * T92：一次性回填 —— 把 {@code credibility_signals} 为空的存量岗位算一遍并落库。
     *
     * <p><b>为什么做成端点而不是启动时自动跑</b>：启动时跑会把"服务启不启动"
     * 和"这 892 条算没算完"绑在一起 —— 算一半崩了没人知道，重启又从头来，
     * 而启动耗时里混进一段不可控的全表计算，排障时很难归因。
     * 做成端点后：可重复执行（幂等，只挑 NULL 的）、能看回执（本次处理几条、还剩几条）、
     * 可分多批跑、失败不影响服务本身。
     *
     * <p>不传 limit 时按 {@code CredibilityPersistenceService#BACKFILL_MAX_BATCH} 上限跑一批，
     * 剩得多就多调几次（返回里的 {@code pending} 会告诉你要不要再调）。
     */
    @AuditAction(action = "JOB_CREDIBILITY_BACKFILL", level = "D", target = "JOB")
    @PostMapping("/admin/backfill-credibility")
    public Result<Map<String, Object>> backfillCredibility(@RequestParam(required = false) Integer limit) {
        int handled = jobService.backfillCredibility(limit == null ? 0 : limit);
        long pending = jobService.pendingCredibilityBackfill();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("handled", handled);
        data.put("pending", pending);
        return Result.success(data);
    }

    /**
     * 管理端岗位列表。与求职端 /list 的区别：不限定 status=1，
     * 可通过 status 参数查看已下线的岗位。
     */
    @GetMapping("/admin/list")
    public Result<IPage<Job>> adminList(JobQueryRequest request) {
        return Result.success(jobService.adminList(request));
    }

    @DeleteMapping("/{jobId}")
    public Result<Void> deleteJob(@PathVariable Long jobId) {
        jobService.deleteJob(jobId);
        return Result.success();
    }

    @AuditAction(action = "JOB_STATUS_UPDATE", level = "D", target = "JOB", targetIdParam = "jobId")
    @PutMapping("/{jobId}/status")
    public Result<Void> updateStatus(@PathVariable Long jobId,
                                     @RequestBody JobStatusRequest request) {
        jobService.updateStatus(jobId, request.getStatus(), request.getReason());
        return Result.success();
    }

    // ==================== T102：下架闭环的采集器上报 ====================
    // 这两个端点是给**采集器**（Python 侧的 JD 回填脚本）调用的：
    //   打不开 → POST /{id}/miss    （连续 3 次自动下架）
    //   打得开 → POST /{id}/seen    （刷新 last_seen_at，清 miss_count）
    //
    // 鉴权：走 admin-only（SecurityConfig 里挂了规则）。采集器用管理员 token 调；
    // 没带 token 会被过滤器挡在真 HTTP 403，不会走到这里。
    //
    // 为什么不放 /internal/**：/internal 假设"内网可信"，而这两个端点会**改变岗位可见性**，
    // 值得多一道 token。真正不需要 token 的只有下面那个批量扫描。

    /**
     * 上报"这一条打不开了"（详情 404 / 页面提示已下线 / 没有 JD 锚点）。
     *
     * <p>body 可省略；带 {@code {"reason":"…"}} 时用上报的值作为下架原因（默认 {@code detail_404}）。
     */
    @PostMapping("/{jobId}/miss")
    public Result<Map<String, Object>> reportMiss(@PathVariable Long jobId,
                                                  @RequestBody(required = false) Map<String, String> body) {
        String reason = body == null ? null : body.get("reason");
        return Result.success(jobService.reportMiss(jobId, reason));
    }

    /** 上报"这一条还在"：刷新 last_seen_at 并把 miss_count 清零（不会自动恢复已下架的）。 */
    @PostMapping("/{jobId}/seen")
    public Result<Map<String, Object>> reportSeen(@PathVariable Long jobId) {
        return Result.success(jobService.reportSeen(jobId));
    }

    // ==================== T107：岗位下架标注（用户端） ====================
    // 这条链路与上面两条"采集器上报"是**完全不同的主体**：
    //   /miss、/seen 是采集器用管理员 token 报"我爬到的页面还在不在"；
    //   /offline-report 是**求职者**用他自己的 token 报"我点进去发现它下架了"。
    // 两者都会影响岗位的可见性，但语义不同 —— 用户标注**不直接改 status**，
    // 只进核实队列，由管理员确认（避免一个人点一下就把岗位摘掉）。

    /**
     * 标注"这个岗位已下架"（登录用户）。
     *
     * <p><b>幂等</b>：同一用户对同一岗位重复提交，返回<b>既有记录</b>（{@code duplicate=true}），
     * 不报错、也不消耗当天限额 —— 用户点第二下不该被当成第二次上报。
     *
     * <p><b>返回</b> {@code {reportId, remainingToday, duplicate, status, message}}；
     * 超限返回业务码 <b>429 + REPORT_LIMIT_EXCEEDED</b>，被封禁返回 <b>403 + REPORT_BANNED</b>
     * （HTTP 仍为 200，与本项目"业务上不同意走 body.code"的主口径一致，见 {@code TokenAuth}）。
     *
     * <p>身份只从 token 取：请求体里没有 userId，路径里的 jobId 由服务端校验是否存在。
     */
    @PostMapping("/{jobId}/offline-report")
    public Result<OfflineReportResponse> reportOffline(
            @PathVariable Long jobId,
            @RequestBody(required = false) OfflineReportRequest body,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        try {
            // T215：带 requestId 时回放首次 Result JSON；不带则原样走 T107 业务去重。
            // 幂等包在 401 判断之后 —— 匿名请求碰不到 Redis。
            return idempotency.execute(
                    "offline-report",
                    userId,
                    body == null ? null : body.getRequestId(),
                    new TypeReference<Result<OfflineReportResponse>>() { },
                    () -> Result.success(offlineReportService.report(jobId, userId,
                            body == null ? null : body.getReason())));
        } catch (OfflineReportException e) {
            // 只接自己那一个异常类型：429 是"今天标够了"，403 是"你被限制了"，
            // 两者的用户动作完全不同（明天再来 vs 找管理员），不能混成一个 500。
            log.info("[T107] 标注被拒绝：jobId={}, userId={}, code={}, reason={}",
                    jobId, userId, e.getCodeName(), e.getMessage());
            return Result.error(e.getCode(), e.getCodeName() + ": " + e.getMessage());
        }
    }

    /**
     * 查询"我对这个岗位的标注状态"（登录用户）。
     *
     * <p>为什么需要一个 GET：详情页一打开就要决定入口长什么样 ——
     * 「标注：这个岗位已下架」/「已标注，等待核实」/ 置灰的"已被限制"。
     * 这三态都依赖服务端（换设备、清缓存、管理员解除封禁之后前端本地存的全是假的）。
     */
    @GetMapping("/{jobId}/offline-report")
    public Result<OfflineReportStatusResponse> offlineReportStatus(
            @PathVariable Long jobId,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        return Result.success(offlineReportService.status(jobId, userId));
    }

    /** 岗位类型分布，供大盘饼图使用 */
    @GetMapping("/type-distribution")
    public Result<List<Map<String, Object>>> typeDistribution() {
        return Result.success(jobService.typeDistribution());
    }

    /** 采集概况：今日、本周、来源数、成功率 */
    @GetMapping("/crawl-summary")
    public Result<Map<String, Object>> crawlSummary() {
        return Result.success(jobService.crawlSummary());
    }

    /** 最近 N 天每日入库量，供大盘趋势图使用 */
    @GetMapping("/crawl-stats")
    public Result<List<Map<String, Object>>> crawlStats(@RequestParam(defaultValue = "7") Integer days) {
        return Result.success(jobService.crawlStats(days == null ? 7 : days));
    }

    // ==================== T19：招聘方身份与岗位可信度 ====================

    /**
     * 招聘方身份覆盖率诊断。
     *
     * <p>这个接口刻意把"行业字段只覆盖了一部分"这个数据缺口一起返回 ——
     * 答辩时主动亮出覆盖率，比被问到才承认可信得多。
     *
     * <p>注意路径是字面量 {@code /employer-stats}，与 {@code /{jobId}/credibility}
     * 不冲突（Spring 按路径段数匹配，"employer-stats" 只有一个段）。
     */
    @GetMapping("/employer-stats")
    public Result<EmployerStatsResponse> employerStats() {
        return Result.success(jobService.employerStats());
    }

    /**
     * 单条岗位的可信度报告：等级 + 全部信号（每条带 matchedText 原文引用）。
     *
     * <p>用 GET + 路径参数而不是 POST：这是纯查询、无副作用、可缓存，
     * 而且演示时可以直接用浏览器或 curl 打开验证，不需要构造请求体。
     */
    @GetMapping("/{jobId}/credibility")
    public Result<CredibilityReportResponse> credibility(@PathVariable Long jobId) {
        return Result.success(jobService.credibilityReport(jobId));
    }

    /** 全库可信度等级分布 + 每个信号的命中条数。 */
    @GetMapping("/credibility-stats")
    public Result<CredibilityStatsResponse> credibilityStats() {
        return Result.success(jobService.credibilityStats());
    }

    /**
     * T96 任务1：一批岗位的可信度报告，一次拿全。
     *
     * <p><b>为什么要有它</b>：改之前打开一次「智能匹配」要并发 20 个
     * {@code /api/job/{id}/credibility} —— 20 次往返、20 份重复的跨表上下文、
     * 20 次核验缓存查询，而它们拿的是同一批上下文。这个接口把请求数压到 1，
     * 并且把"每条都重算"改成"库里有就读、没有才算"。
     *
     * <p><b>上限 50 是刻意的</b>：这个接口是为"一屏推荐（20 条）"设计的，
     * 不是全库扫描入口。不限量的话，一个 {@code jobIds=[1..5000]} 就能让服务端
     * 把整个库算一遍并写回 —— 那是 {@code /admin/backfill-credibility} 的活，
     * 而且它是管理员端点、有批次上限。超限时给 400 并说明原因，
     * 而不是"悄悄只处理前 50 条"（静默截断比报错难查得多）。
     *
     * <p><b>400 走的是本项目主口径</b>：HTTP 200 + body 里 {@code code=400} + 说明文案
     * （与 401/403/429 一致，见 {@code SubmitRateLimitedException} 的注释）。
     * 前端 axios 只在 HTTP ≥ 400 时 reject，走主口径这句说明才能原样显示给用户。
     *
     * <p><b>单条接口刻意保持原样</b>：岗位详情页还在用它，而且它每次实时计算
     * （不读库缓存）—— 详情页要看的就是"此刻"的结论，改了反而会让详情页与批量口径不一致。
     */
    public static final int MAX_CREDIBILITY_BATCH = 50;

    @PostMapping("/credibility/batch")
    public Result<Map<Long, CredibilityReportResponse>> credibilityBatch(
            @RequestBody(required = false) CredibilityBatchRequest request) {
        List<Long> ids = request == null ? null : request.getJobIds();
        if (ids == null || ids.isEmpty()) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), "jobIds 不能为空");
        }
        // 按去重后的条数判上限：前端传了重复 id 不该被算成"超量"。
        long distinct = ids.stream().filter(Objects::nonNull).distinct().count();
        if (distinct > MAX_CREDIBILITY_BATCH) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(),
                    "一次最多查 " + MAX_CREDIBILITY_BATCH + " 条，本次去重后 " + distinct + " 条。"
                            + "本接口给「一屏推荐」用，不是全库扫描入口 —— "
                            + "全库请走 GET /api/job/credibility-stats，想重算落库请走 "
                            + "POST /api/job/admin/backfill-credibility。");
        }
        return Result.success(jobService.credibilityReportBatch(ids));
    }

    /**
     * T96 任务2：管理端「数据质量」概览。
     *
     * <p>路径挂在 {@code /api/job/admin/} 下而不是 {@code /api/job/}：它统计的是全库，
     * 只对管理员开放（规则在 {@code SecurityConfig}）。管理端页面实际访问的是
     * admin-service 的 {@code GET /api/admin/data-quality}，由它转过来 ——
     * 前端不需要知道数据在哪个服务里。
     */
    @GetMapping("/admin/data-quality")
    public Result<DataQualityResponse> dataQuality() {
        return Result.success(jobService.dataQuality());
    }

    // ==================== T23/P0：数据新鲜度 ====================

    /**
     * 全库数据新鲜度分布：各档计数 + 按来源分组 + 最早/最晚<b>采集</b>时间。
     *
     * <p>这个接口存在的意义是让"数据有多旧"成为<b>系统自己能说出来的事实</b>。
     * T23 之前这个问题只能回答"我查一下数据库"——招聘会上被问到会很难看。
     *
     * <p><b>T43 口径纠正：</b>"多旧"按<b>采集时间</b> {@code created_at} 算，不再按 {@code updated_at}。
     * 因为入库对重复职位是"已存在则跳过"，重采不会回写这一行，{@code created_at} 才是
     * "我们什么时候采到的"；而 {@code updated_at} 会被回填、上下线这类非数据写入刷新
     * （S6 事故实证：159 行被刷成当天，43 条陈旧数据凭空消失）。
     *
     * <p>口径与 {@code SELECT COUNT(*), MAX(created_at), MIN(created_at) FROM job WHERE status=1}
     * 严格对齐，可以直接互相验证。
     */
    @GetMapping("/freshness-stats")
    public Result<FreshnessStatsResponse> freshnessStats() {
        return Result.success(jobService.freshnessStats());
    }

    // ==================== T23/P1：重新采集 ====================

    /**
     * 列出需要重新采集的岗位。
     *
     * <p>与"覆盖率"是什么关系：T17 之后行业只覆盖了一部分，而<b>"哪些行还没有行业值"
     * 就是"哪些行该刷新"</b> —— 新鲜度与覆盖率在这里共用同一批数据。
     *
     * @param reason missing_industry / missing_scale / stale
     * @param limit  最多返回多少条，上限 20
     */
    @GetMapping("/refresh-candidates")
    public Result<List<Map<String, Object>>> refreshCandidates(
            @RequestParam String reason,
            @RequestParam(defaultValue = "10") Integer limit) {
        return Result.success(jobService.refreshCandidates(reason, limit == null ? 10 : limit));
    }

    /**
     * 生成刷新计划 —— <b>注意它不执行采集</b>，返回的只是"该刷哪些、用什么关键词"。
     *
     * <p>为什么用 POST：它有请求体。虽然语义上是查询，但需求书指定了 POST /api/job/refresh，
     * 且"生成计划"在概念上是一次提交动作。
     *
     * <p>幂等性：同样的入参连续调用返回同样的计划（按传入顺序、不取随机、不取当前时间）。
     */
    @PostMapping("/refresh")
    public Result<Map<String, Object>> buildRefreshPlan(@RequestBody(required = false) RefreshRequest request) {
        RefreshRequest body = request != null ? request : new RefreshRequest();
        List<Map<String, Object>> plan = jobService.buildRefreshPlan(
                body.getReason(), body.getJobIds(), body.getLimit());

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reason", body.getReason());
        payload.put("count", plan.size());
        payload.put("action", RefreshConstants.ACTION_REFRESH);
        payload.put("plan", plan);
        payload.put("note", RefreshConstants.PLAN_NOTE);
        payload.put("generatedBy", "job-service");
        // 不放时间戳：放了就破坏幂等（同样的入参两次调用返回体不同）。
        return Result.success(payload);
    }

    /**
     * 岗位上下线状态同步（P1 可选项）。
     *
     * <p><b>如实说明：本接口目前不执行真实同步。</b>
     * 要知道一条平台岗位是否已下线，必须去平台重新抓 —— 而 T23 铁律 2 禁止发起真实采集
     * （风控刚解封）。所以这里只返回"要同步它需要什么"（source_url / 当前 status /
     * 建议关键词），并把 {@code syncPerformed} 明确置为 false。
     *
     * <p>为什么不做成"假装同步成功"：一个永远返回成功的接口比没有这个接口更危险，
     * 它会让管理端以为状态已经同步过了。
     */
    @PostMapping("/{jobId}/status/sync")
    public Result<Map<String, Object>> syncStatus(@PathVariable Long jobId) {
        return Result.success(jobService.statusSyncInfo(jobId));
    }

    // ==================== T29：工商主体核验（全部用户触发） ====================

    /**
     * 核验该岗位所属公司的工商主体。<b>单条，会消耗天眼AI 额度。</b>
     *
     * <p>为什么是 POST 而不是 GET：它有副作用 —— 会调用外部工具并消耗账号额度，
     * 还会写缓存。GET 的语义是"安全的、可重复的读取"，用它会让浏览器预取、
     * 爬虫、甚至用户刷新页面都变成扣额度的动作。
     *
     * <p>{@code force=false}（默认）时命中缓存直接返回，<b>0 次调用</b>。
     */
    @PostMapping("/{jobId}/verify-company")
    public Result<CompanyVerification> verifyCompany(@PathVariable Long jobId,
                                                     @RequestParam(defaultValue = "false") boolean force) {
        return Result.success(jobService.verifyCompany(jobId, force));
    }

    /**
     * 批量核验（≤10 家，超限 400）。
     *
     * <p><b>刻意没有"核验全部"这种入口</b>，上限 10 家也不是可配的软限制：
     * 用户的口径是"只有需要判断时去调用工具"，一把梭全量核验既违背这个口径，
     * 也等于把账号额度在几秒钟内烧光。
     */
    @PostMapping("/verify-companies")
    public Result<CompanyVerifyBatchResponse> verifyCompanies(@RequestBody(required = false) CompanyVerifyRequest request) {
        return Result.success(jobService.verifyCompanies(request));
    }

    /**
     * 额度说明文案。前端在"用天眼AI核验"按钮旁展示，确保用户知情。
     *
     * <p>用 GET：纯读取、无副作用、可缓存。装成接口而不是前端硬编码，
     * 是为了让"单次上限 / 单家调用次数 / 零成本路径"只有一个定义处。
     */
    @GetMapping("/verify-quota-note")
    public Result<CompanyVerifyQuotaResponse> verifyQuotaNote() {
        return Result.success(jobService.verifyQuotaNote());
    }
}