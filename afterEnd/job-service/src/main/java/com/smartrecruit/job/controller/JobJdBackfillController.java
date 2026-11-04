package com.smartrecruit.job.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.job.budget.BudgetRefusedException;
import com.smartrecruit.job.dto.JdBackfillRequest;
import com.smartrecruit.job.dto.JdBackfillResponse;
import com.smartrecruit.job.dto.JdBackfillSubmitResponse;
import com.smartrecruit.job.dto.JdBackfillTaskStatus;
import com.smartrecruit.job.service.JobIngestService;
import com.smartrecruit.job.service.impl.JdBackfillTaskRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端「存量 JD 批量回填」（T112/B 建立，T113 改为异步）。
 *
 * <h3>为什么路径是 /api/job/admin/jobs/backfill-jd</h3>
 * 本服务的惯例是"管理端端点都挂在 {@code /api/job/admin/**} 下"，且由
 * {@code SecurityConfig} 里的 {@code AdminOnlyAuthFilter} 逐条登记为 admin-only
 * （job-service 不像 admin-service 那样整段 {@code /api/admin/**} 一刀切）。
 * 管理端真实入口是 admin-service 的 {@code POST /api/admin/jobs/backfill-jd}，
 * 它通过 Feign 转发到这里 —— 两层都是管理员校验，直连 8083 也绕不过去。
 *
 * <h3>为什么逻辑放 job-service 而不是 admin-service</h3>
 * 回填要读写 {@code job} 表、要调采集端、要用与入库完全相同的 JD 判定规则
 * （{@code JobIngestServiceImpl#resolveJdText}）。这三样都在本服务里。
 * 放 admin-service 就得把 JD 判定逻辑抄一份 —— 两份规则迟早分叉，而分叉的表现是
 * "日常入库补不上的，批量也补不上"，或者反过来，很难查。
 *
 * <h3>T113：从「同步慢接口」改成「受理 + 轮询」</h3>
 * 原先是同步跑完才返回：5 条实测 344s，而无状态的 HTTP 请求挂 6 分钟，
 * 前端只能干等（axios 全局超时 10s，实际早就断了），看起来就像卡死。
 * 现在两个端点分工：
 * <ul>
 *   <li>{@code POST} —— <b>HTTP 202</b> + {@code {taskId, total}}，耗时与条数无关；</li>
 *   <li>{@code GET .../{taskId}} —— 当前进度，前端 2 秒轮一次，
 *       能看到 {@code done} 从 0 涨到 total。</li>
 * </ul>
 *
 * <p><b>仍然保留同步入口</b>：请求体里显式给 {@code "async": false} 就走老的同步路径
 * （HTTP 200 + 完整结果）。它有两个用处，都不是"兼容包袱"：
 * ① 脚本/复验要一次拿到最终结果；② 异步与同步共用同一份编排实现，
 * 两条路径的结果可以直接对账（工单验收第 3 条要的"最终响应与同步结果一致"就是这么验的）。
 */
@Slf4j
@RestController
@RequestMapping("/api/job/admin/jobs")
@RequiredArgsConstructor
public class JobJdBackfillController {

    private final JobIngestService jobIngestService;

    /**
     * 提交批量补 JD 任务。
     *
     * <p>入参二选一：
     * <ul>
     *   <li>{@code {"jobIds":[64,65]}} —— 点名补这几条；</li>
     *   <li>{@code {"source":"boss","limit":10,"onlyMissing":true}} —— 按来源取一批缺 JD 的。</li>
     * </ul>
     *
     * <p>入参非法时回 <b>HTTP 200 + body.code=400</b>（本项目主口径，与
     * {@code /api/job/credibility/batch} 一致）：前端 axios 只在 HTTP ≥ 400 时 reject，
     * 走主口径这句说明才能原样显示给管理员。
     */
    @PostMapping("/backfill-jd")
    public ResponseEntity<Result<?>> backfillJd(@RequestBody(required = false) JdBackfillRequest request) {
        try {
            // 显式给 false 才走同步：默认必须是异步 —— "默认行为"决定了没人注意时会发生什么，
            // 而默认同步意味着任何一次误点都会占住一个 HTTP 连接好几分钟。
            boolean sync = request != null && Boolean.FALSE.equals(request.getAsync());
            if (sync) {
                JdBackfillResponse response = jobIngestService.backfillJd(request);
                return ResponseEntity.ok(Result.success(response));
            }
            JdBackfillSubmitResponse accepted = jobIngestService.submitBackfillJd(request);
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(Result.success(accepted));
        } catch (BudgetRefusedException e) {
            // T147：额度不足不是"参数错"，也不是 500 —— 它是**可预期的业务拒绝**。
            //
            // T170 之前这里刻意回 HTTP 200 + body.code=429（"前端只在 HTTP ≥ 400 时 reject，
            // 走主口径才能把'今日详情页已用 132/150…'原样显示出来"）。
            // **那个理由已经不成立**：T170 起 429 在 HTTP 语义码白名单里，
            // ResultStatusAdvice 会把它翻成真 HTTP 429；前端 request.js 的兼容层见到
            // 响应体带 code:number 就 resolve，那句额度文案照旧原样落到页面上。
            // 保留 ResponseEntity.ok(...) 不改：这里只负责把 code 放进 body，
            // 而 advice 对"code≠200"的响应会重新 setStatusCode —— 也就是 ok(200) 会被
            // 按 body.code 覆盖成 429/400。控制器不用自己算状态码，全站只有一处规则。
            int code = BudgetRefusedException.DAILY_LIMIT.equals(e.getCode())
                    ? ResultCode.TOO_MANY_REQUESTS.getCode()
                    : ResultCode.BAD_REQUEST.getCode();
            log.info("[T147] 回填提交被额度拒绝：code={}, msg={}", e.getCode(), e.getMessage());
            return ResponseEntity.ok(Result.error(code, "[" + e.getCode() + "] " + e.getMessage()));
        } catch (IllegalArgumentException e) {
            // 参数问题：给原因，不给堆栈。这条路径上没有"半途失败"，不会有数据被写坏。
            return ResponseEntity.ok(Result.error(ResultCode.BAD_REQUEST.getCode(), e.getMessage()));
        }
    }

    /**
     * 查任务进度。
     *
     * <p>返回 {@code {taskId, status, total, done, updated, skipped, notFound, failed, items[]}}：
     * {@code status} 只会从 {@code running} 变成 {@code done}（或 {@code aborted}），
     * 恒有 {@code done == updated + skipped + notFound + failed}。
     *
     * <p><b>任务不存在时回 HTTP 200 + body.code=404</b>，而不是 HTTP 404：
     * 本项目前端的主口径是"看 body.code"（{@code request.js} 只在 HTTP ≥ 400 时 reject），
     * 轮询场景下把 404 变成一次网络层 reject 会被当成接口故障弹窗 —— 而"任务过期了"不是故障。
     */
    @GetMapping("/backfill-jd/{taskId}")
    public Result<JdBackfillTaskStatus> backfillTask(@PathVariable String taskId) {
        JdBackfillTaskStatus status = jobIngestService.getBackfillTask(taskId);
        if (status == null) {
            return Result.error(ResultCode.NOT_FOUND.getCode(),
                    "任务不存在或已过期（任务只保留最近 " + JdBackfillTaskRegistry.MAX_KEPT
                            + " 个，且服务重启后失效；重新提交一次即可，接口幂等）");
        }
        return Result.success(status);
    }
}
