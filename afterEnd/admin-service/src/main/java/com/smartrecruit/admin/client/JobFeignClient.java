package com.smartrecruit.admin.client;

import com.smartrecruit.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

/**
 * 调用 job-service。
 *
 * <p>返回值统一用 Map 接收而不是各自的实体类：管理端只是把数据透传给前端，
 * 不需要理解 job 的内部结构，用 Map 可以避免在 admin-service 里重复定义一份
 * 实体、也不会因为对方加了字段就反序列化失败。
 */
@FeignClient(name = "job-service")
public interface JobFeignClient {

    @GetMapping("/api/job/crawl-summary")
    Result<Map<String, Object>> crawlSummary();

    @GetMapping("/api/job/crawl-stats")
    Result<List<Map<String, Object>>> crawlStats(@RequestParam("days") int days);

    @GetMapping("/api/job/type-distribution")
    Result<List<Map<String, Object>>> typeDistribution();

    /**
     * 清洗入库。
     *
     * <p>采集任务把从采集端拿到的原始 JSON 通过 rawText 传进来，复用
     * job-service 已有的那套逻辑：URL 指纹去重、字段按列宽截断、
     * 技能标签查重后落 job_skill。这些防御逻辑没必要在管理端再抄一遍。
     */
    @PostMapping("/api/job/ingest")
    Result<Map<String, Object>> ingest(@RequestBody Map<String, Object> body);
}
