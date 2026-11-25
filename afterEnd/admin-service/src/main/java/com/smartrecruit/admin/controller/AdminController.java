package com.smartrecruit.admin.controller;

import com.smartrecruit.admin.client.JobFeignClient;
import com.smartrecruit.admin.client.ResumeFeignClient;
import com.smartrecruit.admin.client.UserFeignClient;
import com.smartrecruit.admin.dto.CrawlStartRequest;
import com.smartrecruit.admin.dto.UserStatusRequest;
import com.smartrecruit.admin.entity.CrawlTask;
import com.smartrecruit.admin.service.CrawlTaskService;
import com.smartrecruit.common.audit.annotation.AuditAction;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 管理端接口。
 *
 * <p>这一组接口在网关里前缀是 /api/admin/**，独立成一个服务而不是塞进
 * job-service，原因是它天然是聚合层：大盘要同时读 job / resume / user
 * 三方的数据，采集任务又需要自己的调度状态。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminController {

    private final CrawlTaskService crawlTaskService;
    private final JobFeignClient jobFeignClient;
    private final ResumeFeignClient resumeFeignClient;
    private final UserFeignClient userFeignClient;

    /**
     * 大盘聚合数据。
     * 前端目前是分开调各个统计接口的，这个接口保留为一次请求拿全量，
     * 页面首屏想减少请求数时可以直接换过来用。
     */
    @GetMapping("/dashboard")
    public Result<Map<String, Object>> dashboard() {
        Map<String, Object> data = new LinkedHashMap<>();

        Map<String, Object> job = new LinkedHashMap<>();
        job.put("crawl", unwrap(jobFeignClient.crawlSummary()));
        job.put("typeDistribution", orEmpty(unwrap(jobFeignClient.typeDistribution())));
        data.put("job", job);

        Map<String, Object> resume = new LinkedHashMap<>();
        resume.put("parse", unwrap(resumeFeignClient.parseSummary()));
        data.put("resume", resume);

        List<Map<String, Object>> users = orEmpty(unwrap(userFeignClient.list()));
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("total", users.size());
        user.put("seekerCount", users.stream().filter(u -> isValue(u.get("role"), 0)).count());
        user.put("disabledCount", users.stream().filter(u -> isValue(u.get("status"), 0)).count());
        data.put("user", user);

        return Result.success(data);
    }

    /**
     * T96 任务2：管理端「数据质量」卡片。
     *
     * <p><b>这个接口的用处</b>：库里有 1306 条岗位，但"其中多少条是完整的"此前
     * 只能靠人去查数据库。卡片把它变成一个一眼能读完的数字 —— 答辩被问
     * "你的数据有多全"时，这就是答案，而且它<b>连缺口一起显示</b>
     * （哪个来源的 JD 覆盖率低、多少条超过 30 天没重采）。
     *
     * <p><b>为什么转一层而不是让前端直接打 job-service</b>：管理端的所有接口都在
     * {@code /api/admin/**} 下，由 {@code AdminOnlyAuthFilter} 统一收口；
     * 让前端直连 {@code /api/job/admin/data-quality} 也拦得住（那边也加了 admin-only 规则），
     * 但那样前端就要知道"这个数据其实住在 job-service"，管理端页面的取数路径会越来越乱。
     *
     * <p>数据本身由 job-service 计算并缓存 60 秒，这里没有第二次计算。
     */
    @GetMapping("/data-quality")
    public Result<Map<String, Object>> dataQuality() {
        return Result.success(unwrap(jobFeignClient.dataQuality()));
    }

    // ==================== 采集任务 ====================

    /**
     * 启动采集任务，立即返回任务对象（含 taskId），实际抓取在后台跑。
     *
     * <p><b>为什么要把 Authorization 读出来往下传（T56）</b>：任务的每一页数据最后都要靠
     * {@code POST /api/job/ingest} 入库，而那个接口已经收成"仅管理员"。
     * 抓取逻辑跑在 {@code crawl-task} 后台线程里，拿不到请求上下文，
     * 所以在这里（<b>还在 Tomcat 请求线程里</b>）把调用者的 token 抓下来交给任务，
     * 由它一路带到 Feign 调用上。见 {@code CrawlTaskServiceImpl#ingest}。
     *
     * <p>能进到这个方法的请求本身已经通过了 {@code /api/admin/**} 的管理员过滤，
     * 所以这里拿到的 token 必然是管理员的 —— 不需要也不应该额外签一个身份。
     */
    @AuditAction(action = "SPIDER_START", level = "D", target = "CRAWL_TASK")
    @PostMapping("/spider/start")
    public Result<CrawlTask> startSpider(@RequestBody CrawlStartRequest request,
                                         @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                         String authorization) {
        CrawlTask task = crawlTaskService.start(request, authorization);
        return Result.success(task);
    }

    /** 请求停止任务。当前页处理完才真正停下，避免留下写了一半的数据 */
    @AuditAction(action = "SPIDER_STOP", level = "D", target = "CRAWL_TASK", targetIdParam = "id")
    @PostMapping("/spider/{id}/stop")
    public Result<Void> stopSpider(@PathVariable Long id) {
        crawlTaskService.stop(id);
        return Result.success();
    }

    /** 采集任务列表（含实时进度） */
    @GetMapping("/tasks")
    public Result<List<CrawlTask>> tasks() {
        return Result.success(crawlTaskService.listTasks());
    }

    // ==================== 用户管理 ====================

    /**
     * 用户列表（分页）。
     *
     * <p>user-service 的 /list 返回全量，这里在内存里过滤分页。管理端用户规模
     * 本来就小，为它专门加一套分页查询收益不大；等用户量真的上来，
     * 应该把 keyword/status/page 下推到 user-service 用 SQL 分页。
     */
    @GetMapping("/users")
    public Result<Map<String, Object>> users(@RequestParam(required = false) String keyword,
                                             @RequestParam(required = false) Integer status,
                                             @RequestParam(defaultValue = "1") Integer page,
                                             @RequestParam(defaultValue = "10") Integer size) {
        List<Map<String, Object>> all = orEmpty(unwrap(userFeignClient.list()));

        List<Map<String, Object>> filtered = all.stream()
                .filter(u -> matchesKeyword(u, keyword))
                .filter(u -> status == null || isValue(u.get("status"), status))
                .toList();

        int pageNo = Math.max(1, page == null ? 1 : page);
        int pageSize = Math.max(1, size == null ? 10 : size);
        int from = Math.min((pageNo - 1) * pageSize, filtered.size());
        int to = Math.min(from + pageSize, filtered.size());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("records", filtered.subList(from, to));
        data.put("total", filtered.size());
        data.put("page", pageNo);
        data.put("size", pageSize);
        return Result.success(data);
    }

    /**
     * 修改用户状态（拉黑 / 恢复），转发给 user-service 执行。
     *
     * <p><b>T222 ③：这里必须把下游的结果如实说出来</b>。改前是
     * {@code userFeignClient.updateStatus(id, request); return Result.success();} ——
     * 下游返回什么都丢掉，于是出现两个问题：
     * <ul>
     *   <li>目标用户不存在：user-service 回 {@code code=600「用户不存在」}，管理端却回 200，
     *       页面上"操作成功"，库里什么都没变；</li>
     *   <li>审计：{@code AdminAuditAspect} 按<b>本方法的返回值</b>判成败，
     *       一个恒 200 的返回值意味着<b>每次失败都记成 SUCCESS</b>，
     *       而"谁在什么时候试图禁用谁、为什么没成"恰恰是审计最该回答的问题。</li>
     * </ul>
     *
     * <p><b>透传方式</b>：把下游的 code/message 原样变成自己的返回值。
     * <ul>
     *   <li>600（用户不存在）→ HTTP 404（{@code ResultStatusAdvice} 里有登记）→ 审计 FAIL；</li>
     *   <li>400（status 只允许 0/1）→ HTTP 400 → 审计 FAIL；</li>
     *   <li>其余非 200 同理透传，不再出现"下游失败、上游报成功"。</li>
     * </ul>
     * 这样"目标不存在"和"参数错"在审计里都是 {@code result=FAIL} + {@code error_msg}，
     * 而不是一条干净的 SUCCESS。
     */
    @AuditAction(action = "USER_STATUS_UPDATE", level = "D", target = "USER", targetIdParam = "id")
    @PutMapping("/users/{id}")
    public Result<Void> updateUserStatus(@PathVariable Long id,
                                         @RequestBody UserStatusRequest request) {
        Result<Void> downstream = userFeignClient.updateStatus(id, request);
        if (downstream == null) {
            // 依赖服务连通但没回统一信封：这是故障，按 503 报，别装作成功。
            return Result.error(ResultCode.SERVICE_UNAVAILABLE.getCode(),
                    "用户服务未返回结果，无法确认状态是否已修改");
        }
        Integer code = downstream.getCode();
        if (code == null || code != 200) {
            // 原样透传下游业务码与文案：600 → 404、400 → 400（映射表见 ResultStatusAdvice）。
            // message 为空时补一句人话 —— 审计的 error_msg 与页面提示都读它。
            return Result.error(code == null ? ResultCode.ERROR.getCode() : code,
                    downstream.getMessage() == null || downstream.getMessage().isBlank()
                            ? "修改用户状态失败" : downstream.getMessage());
        }
        return Result.success();
    }

    // ==================== 辅助 ====================

    /**
     * 拆开 Feign 返回的 Result。
     * 依赖服务返回非 200 时直接抛异常——否则管理端会把一个失败当成
     * 空数据渲染出来，页面上看起来"数据是 0"，实际是对方服务出问题了。
     */
    private <T> T unwrap(Result<T> result) {
        if (result == null || result.getCode() == null || result.getCode() != 200) {
            throw new RuntimeException("依赖服务返回失败："
                    + (result == null ? "空响应" : result.getMessage()));
        }
        return result.getData();
    }

    private <T> List<T> orEmpty(List<T> list) {
        return list == null ? Collections.emptyList() : list;
    }

    private boolean isValue(Object value, Integer expected) {
        return value instanceof Number number && Objects.equals(number.intValue(), expected);
    }

    private boolean matchesKeyword(Map<String, Object> user, String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return true;
        }
        String lower = keyword.trim().toLowerCase();
        return containsIgnoreCase(user.get("username"), lower)
                || containsIgnoreCase(user.get("email"), lower);
    }

    private boolean containsIgnoreCase(Object value, String lowerKeyword) {
        return value != null && value.toString().toLowerCase().contains(lowerKeyword);
    }
}
