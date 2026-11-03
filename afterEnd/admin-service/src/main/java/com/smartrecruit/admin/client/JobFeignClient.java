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

    // ==================== T147：每日采集页数额度 ====================

    /**
     * 查当天额度（列表页 / 详情页各自的"已用 / 上限 / 剩余"）。
     *
     * <p>额度账本归 job-service 所有（库存、采集、回填都在那边），本服务只转发，
     * 不在 admin-service 再抄一遍"什么算一页"的换算 —— 两份口径迟早分叉，
     * 而分叉的表现是"页面显示还剩 10 页，实际提交却被拒"。
     */
    @GetMapping("/api/job/admin/crawl-budget")
    Result<Map<String, Object>> crawlBudget(
            @RequestHeader(value = "Authorization", required = false) String authorization);

    /**
     * 预占额度（提交采集任务时调用）。
     *
     * <p>{@code authorization} 显式传：{@code start()} 虽然跑在请求线程里，
     * 但把身份显式带下去可以让调用链一眼看清"这次预占是替谁记的账"。
     * 配额不足时 job-service 回 body.code=429 + 带数字的文案，本层原样透传。
     */
    @PostMapping("/api/job/admin/crawl-budget/reserve")
    Result<Map<String, Object>> reserveCrawlBudget(@RequestBody Map<String, Object> body,
                                                   @RequestHeader(value = "Authorization", required = false) String authorization);

    /**
     * 结算预占（采集任务结束时调用）。
     *
     * <p>结算<b>必须</b>显式带 authorization：它在 {@code crawl-task} 后台线程里执行，
     * {@code FeignAuthPropagationInterceptor} 依赖的 {@code RequestContextHolder} 是 ThreadLocal，
     * 后台线程拿不到（与 {@code /api/job/ingest} 同一条理由，见 T56）。
     */
    @PostMapping("/api/job/admin/crawl-budget/finish")
    Result<Map<String, Object>> finishCrawlBudget(@RequestBody Map<String, Object> body,
                                                  @RequestHeader(value = "Authorization", required = false) String authorization);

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
     * <p><b>T162：带了护栏，所以多两个参数</b>
     * <ul>
     *   <li>{@code force} —— false 时若"候选 / 在招"超过阈值，job-service 回
     *       <b>body.code=409</b>（HTTP 仍是 200，见本方法下方说明）；</li>
     *   <li>{@code trigger} —— {@code cron} / {@code manual}，只进审计日志。
     *       由调用方声明而不是让 job-service 自己猜"是不是定时任务" ——
     *       猜错的后果是审计记录指向错误的操作人。</li>
     * </ul>
     *
     * <p><b>为什么 Feign 这里能直接收 409</b>：job-service 回的是 HTTP 200 + body.code=409
     * （项目主口径）。若它回真 409，Feign 的默认 ErrorDecoder 会先抛 {@code FeignException}，
     * 调用方就拿不到 body 里那组"候选/在招/比例"的数字，也就没法写审计。
     *
     * @param days    天数阈值（默认 7，与 offline_reason=not_in_list_7d 同义）
     * @param force   true = 越过比例护栏（本单<b>不</b>真跑这条路径）
     * @param trigger 触发方式（cron / manual）
     */
    @PostMapping("/internal/job/offline-stale")
    Result<Map<String, Object>> offlineStale(@RequestParam("days") int days,
                                             @RequestParam("force") boolean force,
                                             @RequestParam("trigger") String trigger);

    /**
     * T162：下架扫描的<b>只读预览</b>。
     *
     * <p>返回 {@code {days, candidates, totalActive, ratio, bySource, sample, maxRatio, wouldBeRejected}}。
     * job-service 侧一个写操作都没有（不动 job 表，也不 evict 缓存），
     * 所以本方法可以放心做成"管理端随时按一下"的按钮。
     */
    @PostMapping("/internal/job/offline-stale/preview")
    Result<Map<String, Object>> offlineStalePreview(@RequestParam("days") int days);

    /**
     * 触发一次采集额度账本只读核对（决策 1·每日对账）。
     *
     * <p>这是 job-service 的内部端点（{@code /internal/**}，无 token、绑 127.0.0.1），
     * 与 {@code offlineStale} 同一个调度通道：admin-service 已有 {@code @EnableScheduling}，
     * 而 job-service 明确不挂定时任务（见 SecurityConfig）。返回的是差集列表（Map 接收，
     * 不引 job 的内部 DTO）。
     *
     * @param date 归属日（YYYY-MM-DD），由调用方按 Asia/Shanghai 算出后传入
     */
    @PostMapping("/internal/job/budget/reconcile")
    Result<List<Map<String, Object>>> reconcileCrawlBudget(@RequestParam("date") String date);
}
