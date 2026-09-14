package com.smartrecruit.job.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.smartrecruit.job.dto.FilterOptionsResponse;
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
}