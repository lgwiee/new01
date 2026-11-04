package com.smartrecruit.job.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.job.budget.BudgetRefusedException;
import com.smartrecruit.job.budget.CrawlBudgetService;
import com.smartrecruit.job.budget.dto.BudgetOverview;
import com.smartrecruit.job.budget.dto.FinishRequest;
import com.smartrecruit.job.budget.dto.ReserveRequest;
import com.smartrecruit.job.budget.dto.ReserveResponse;
import com.smartrecruit.job.budget.dto.SettleResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 每日采集页数额度（T147）：预占 / 结算 / 查余额 / 清扫。
 *
 * <h3>为什么挂在 {@code /api/job/admin/**} 下</h3>
 * 本服务的惯例就是"管理端端点都在这个前缀下"，并且由
 * {@code SecurityConfig} 里的 {@code AdminOnlyAuthFilter} 逐条登记
 * （job-service 不像 admin-service 那样整段一刀切）。这四个端点会让
 * 「谁还能继续采集」发生变化，权限等级与 {@code POST /api/job/ingest} 同级。
 *
 * <h3>拒绝时回什么状态码（T170 之后已不是 200）</h3>
 * 改前这里刻意回 "HTTP 200 + body.code=429/400"，理由是"前端只在 HTTP ≥ 400 时 reject，
 * 走主口径才能把 body.message 原样显示出来"。
 * <p><b>这段理由在 T170 之后不成立了</b>：{@code ResultStatusAdvice} 把 429/400 翻成真状态码，
 * 所以现在额度不足是<b>真 HTTP 429</b>、参数错是<b>真 HTTP 400</b>；
 * 前端 {@code request.js} 的响应拦截器对手写了兼容层 —— 只要响应体里带 {@code code:number}
 * 就 resolve 出去，控制流与文案呈现跟改前完全一致。两边都不需要为这条链路再写特例。
 * <p>业务码仍然是 429/400（区分"额度不足"与"参数错"），<b>body 里的 code 一个都没动</b>。
 */
@Slf4j
@RestController
@RequestMapping("/api/job/admin/crawl-budget")
@RequiredArgsConstructor
public class CrawlBudgetController {

    private final CrawlBudgetService crawlBudgetService;

    /**
     * 今天还剩多少 —— <b>按平台各一份</b>（T168）。
     *
     * <h3>为什么不是直接返回数组</h3>
     * 旧前端读的是 {@code data.listPagesRemaining} 这种扁平字段。把 data 换成数组，
     * 旧页面上的额度条会立刻变成 {@code undefined/undefined} —— 比不显示更糟，
     * 因为它看起来像"额度是 0"。所以返回 {@link BudgetOverview}：顶层旧字段照旧
     * （值取 boss），数组放在 {@code platforms} 里。见该 DTO 的注释。
     *
     * <p>平台顺序由服务端定死（boss → liepin → zhilian），前端按数组渲染即可。
     */
    @GetMapping
    public Result<BudgetOverview> snapshot(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return Result.success(crawlBudgetService.overview(userIdOf(authorization)));
    }

    /** 预占。额度不足时回 body.code=429 + 带数字的文案。 */
    @PostMapping("/reserve")
    public Result<ReserveResponse> reserve(@RequestBody ReserveRequest request,
                                           @RequestHeader(value = "Authorization", required = false) String authorization) {
        // userId 一律以 token 为准，不信任请求体里的值 —— 否则任何调用方
        // 只要把 userId 改成 0 就能蹭"系统池"的额度，等于额度可以随便切换账户。
        request.setUserId(userIdOf(authorization));
        try {
            return Result.success(crawlBudgetService.reserve(request));
        } catch (BudgetRefusedException e) {
            log.info("[T147] 预占被拒：code={}, msg={}", e.getCode(), e.getMessage());
            return refusal(e);
        } catch (IllegalArgumentException e) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), e.getMessage());
        }
    }

    /** 结算（幂等）。 */
    @PostMapping("/finish")
    public Result<SettleResponse> finish(@RequestBody FinishRequest request) {
        try {
            return Result.success(crawlBudgetService.finish(request.getReservationId(),
                    request.getListPagesUsed(), request.getDetailPagesUsed()));
        } catch (BudgetRefusedException e) {
            log.warn("[T147] 结算被拒：code={}, msg={}", e.getCode(), e.getMessage());
            return refusal(e);
        }
    }

    /**
     * 把超时未上报的预占单标记为未上报（不退款）。
     *
     * <p>为什么做成手动端点而不是 {@code @Scheduled}：本服务此前<b>没有</b>任何定时任务
     * （见 SecurityConfig 的说明），加一个调度线程只为了"改个状态位"，
     * 收益不抵"多一个后台线程 + 多一处要维护的配置"。而且额度在预占时就已经扣了，
     * 不清扫也不会超支 —— 清扫只是让"账上悬着几张单"看得见。
     */
    @PostMapping("/sweep")
    public Result<Integer> sweep(@RequestParam(value = "olderThanMinutes", defaultValue = "30") int olderThanMinutes) {
        return Result.success(crawlBudgetService.markUnreported(olderThanMinutes));
    }

    // ---------- 内部 ----------

    private static Result refusal(BudgetRefusedException e) {
        int code = BudgetRefusedException.DAILY_LIMIT.equals(e.getCode())
                ? ResultCode.TOO_MANY_REQUESTS.getCode()
                : ResultCode.BAD_REQUEST.getCode();
        return Result.error(code, "[" + e.getCode() + "] " + e.getMessage());
    }

    /** 从 token 解 userId；解不出就归到系统池 0（不静默放宽额度，只是记在公共账上）。 */
    private static Long userIdOf(String authorization) {
        Long userId = TokenAuth.userId(authorization);
        return userId == null ? 0L : userId;
    }
}
