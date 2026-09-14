package com.smartrecruit.job.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.job.dto.FilterOptionsResponse;
import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.dto.IngestResponse;
import com.smartrecruit.job.dto.JobDetailResponse;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.dto.JobStatusRequest;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.service.JobIngestService;
import com.smartrecruit.job.service.JobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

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
}