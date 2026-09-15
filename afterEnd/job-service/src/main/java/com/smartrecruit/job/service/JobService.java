package com.smartrecruit.job.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.smartrecruit.job.dto.CredibilityReportResponse;
import com.smartrecruit.job.dto.CredibilityStatsResponse;
import com.smartrecruit.job.dto.EmployerStatsResponse;
import com.smartrecruit.job.dto.FilterOptionsResponse;
import com.smartrecruit.job.dto.FreshnessStatsResponse;
import com.smartrecruit.job.dto.JobDetailResponse;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.entity.Job;

import java.util.List;
import java.util.Map;

public interface JobService {

    IPage<Job> searchJobs(JobQueryRequest request);

    JobDetailResponse getJobDetail(Long jobId);

    /**
     * 筛选下拉选项：在招岗位里 city / experience / education 等字段的去重取值。
     *
     * <p>此前前端 JobList.vue 在调这个接口，后端不存在，导致筛选标签一整排是空的。
     */
    FilterOptionsResponse filterOptions();

    /** 管理端岗位列表：与求职端的区别是不限定 status=1，可按状态筛选。 */
    IPage<Job> adminList(JobQueryRequest request);

    /** 删除岗位，同时清掉 job_skill 关联，避免留下孤儿数据。 */
    void deleteJob(Long jobId);

    /** 岗位上下线：1=上线, 0=下线。 */
    void updateStatus(Long jobId, Integer status);

    /** 岗位类型分布（饼图数据）。 */
    List<Map<String, Object>> typeDistribution();

    /** 采集概况：今日、本周、来源数、成功率。 */
    Map<String, Object> crawlSummary();

    /** 最近 days 天每天的入库量（趋势图数据）。 */
    List<Map<String, Object>> crawlStats(int days);

    // ==================== T19：招聘方身份与岗位可信度 ====================

    /**
     * 招聘方身份覆盖率诊断：各身份的计数 + 行业字段的覆盖率。
     *
     * <p>存在的意义是<b>主动暴露标注不全</b>，而不是只报好消息。
     */
    EmployerStatsResponse employerStats();

    /** 单条岗位的可信度报告：等级 + 全部信号（每条带原文引用）。 */
    CredibilityReportResponse credibilityReport(Long jobId);

    /** 全库可信度分布 + 每个信号的命中条数。 */
    CredibilityStatsResponse credibilityStats();

    /**
     * T23/P0：全库数据新鲜度分布（各档计数 + 按来源分组 + 最早/最晚更新时间）。
     *
     * <p>口径与 {@code SELECT COUNT(*), MAX(updated_at), MIN(updated_at) FROM job WHERE status=1}
     * 严格对齐，可以直接拿 SQL 结果和这个接口的返回值互相验证。
     */
    FreshnessStatsResponse freshnessStats();

    /**
     * T23/P1：列出需要重新采集的岗位。
     *
     * @param reason missing_industry / missing_scale / stale
     * @param limit  最多返回多少条
     */
    List<Map<String, Object>> refreshCandidates(String reason, int limit);

    /**
     * T23/P1：生成刷新计划。
     *
     * <p><b>注意它不采集任何东西。</b>返回的只是"该刷哪些、用什么关键词去搜"的清单，
     * 真正的采集必须走既有链路（drip-collect.ps1 → admin-service → 采集端），
     * 并受窗口时刻表与日上限约束。把"生成计划"和"执行采集"分开，
     * 是为了让风控约束不可能被一个接口调用绕过。
     *
     * @param reason missing_industry / missing_scale / stale
     * @param jobIds 指定岗位；为空时按 limit 从头取
     * @param limit  单次上限，超过 20 直接报错
     */
    List<Map<String, Object>> buildRefreshPlan(String reason, List<Long> jobIds, Integer limit);

    /**
     * T23/P1：岗位状态同步所需的信息。
     *
     * <p><b>它不执行真实同步。</b>要知道平台岗位是否已下线必须重新抓取，
     * 而本轮铁律禁止发起真实采集。所以这里只返回"要同步它需要什么"。
     */
    Map<String, Object> statusSyncInfo(Long jobId);
}