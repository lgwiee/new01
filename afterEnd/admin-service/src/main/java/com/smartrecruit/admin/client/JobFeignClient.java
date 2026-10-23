package com.smartrecruit.admin.client;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.utils.JwtUtils;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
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
     *
     * <p><b>{@code authorization} 为什么是显式参数（T56）</b>：job-service 把
     * {@code POST /api/job/ingest} 收成了"仅管理员"，而采集任务是在<b>后台线程</b>里
     * 调这个接口的 —— 后台线程没有 {@code RequestContextHolder}，
     * {@code FeignAuthPropagationInterceptor} 自动透传不到。
     * 所以由调用方在请求线程里把身份抓下来，显式传到这里。
     * 传 null 是允许的，效果与改之前一致（下游按匿名拦下），不会静默放过。
     */
    /**
     * T96 任务2：管理端「数据质量」卡片的数据源。
     *
     * <p>统计的是 job 表 + job_skill 表，两端都在 job-service 的领域里 ——
     * 这里只做转发，不在 admin-service 另写一套 SQL
     * （同一份口径写两遍，迟早变成两个对不上的数字）。
     *
     * <p>返回值用 {@code Map} 接收（本类注释里的惯例）：admin-service 只透传，
     * 不需要理解内部结构，job-service 加字段也不会让它反序列化失败。
     */
    @GetMapping("/api/job/admin/data-quality")
    Result<Map<String, Object>> dataQuality();

    @PostMapping("/api/job/ingest")
    Result<Map<String, Object>> ingest(@RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                       String authorization,
                                       @RequestBody Map<String, Object> body);

    /**
     * T102：触发一次"太久没出现的岗位自动下架"。
     *
     * <p>打到 job-service 的 {@code /internal/job/offline-stale}（<b>不是</b> /api/**）——
     * 那个端点是服务间内部接口，走的是"内网可信"假设，因此<b>不需要管理员 token</b>。
     * 这正是把它做成 /internal 的原因：定时任务跑在后台线程里，拿不到任何人的 token，
     * 而把某个管理员 7 天有效期的 token 写进定时任务配置，是另一种形式的债。
     *
     * @param days 天数阈值（默认 7，与 offline_reason=not_in_list_7d 同义）
     */
    @PostMapping("/internal/job/offline-stale")
    Result<Map<String, Object>> offlineStale(@RequestParam("days") int days);
}
