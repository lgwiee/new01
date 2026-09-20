package com.smartrecruit.job.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.job.company.CompanyVerification;
import com.smartrecruit.job.dto.CredibilityReportResponse;
import com.smartrecruit.job.dto.CredibilityStatsResponse;
import com.smartrecruit.job.dto.CompanyVerifyBatchResponse;
import com.smartrecruit.job.dto.CompanyVerifyQuotaResponse;
import com.smartrecruit.job.dto.CompanyVerifyRequest;
import com.smartrecruit.job.dto.EmployerStatsResponse;
import com.smartrecruit.job.dto.FilterOptionsResponse;
import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.dto.IngestResponse;
import com.smartrecruit.job.dto.JobDetailResponse;
import com.smartrecruit.job.dto.FreshnessStatsResponse;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.dto.JobStatusRequest;
import com.smartrecruit.job.dto.RefreshRequest;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.util.RefreshConstants;
import com.smartrecruit.job.service.JobIngestService;
import com.smartrecruit.job.service.JobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/job")
@RequiredArgsConstructor
public class JobController {

    private final JobService jobService;
    private final JobIngestService jobIngestService;

    @GetMapping("/list")
    public Result<IPage<Job>> searchJobs(JobQueryRequest request) {
        IPage<Job> jobs = jobService.searchJobs(request);
        return Result.success(jobs);
    }

    @GetMapping("/detail/{jobId}")
    public Result<JobDetailResponse> getJobDetail(@PathVariable Long jobId) {
        JobDetailResponse detail = jobService.getJobDetail(jobId);
        return Result.success(detail);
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

    @PutMapping("/{jobId}/status")
    public Result<Void> updateStatus(@PathVariable Long jobId,
                                     @RequestBody JobStatusRequest request) {
        jobService.updateStatus(jobId, request.getStatus());
        return Result.success();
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