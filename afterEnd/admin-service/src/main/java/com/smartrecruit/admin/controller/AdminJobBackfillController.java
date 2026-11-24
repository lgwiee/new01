package com.smartrecruit.admin.controller;

import com.smartrecruit.admin.client.JobJdBackfillClient;
import com.smartrecruit.common.audit.annotation.AuditAction;
import com.smartrecruit.common.result.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 管理端「存量 JD 批量回填」入口（T112/B 建立，T113 加进度查询）。
 *
 * <h3>为什么这个路径放在 admin-service</h3>
 * 工单给的路径是 {@code POST /api/admin/jobs/backfill-jd}，而网关里
 * {@code /api/admin/**} 只路由到 admin-service；admin-service 的
 * {@code AdminOnlyAuthFilter} 又对 {@code /api/admin/**} 整段做了 role=1 校验。
 * 所以把入口放这里，鉴权是"天然被覆盖"的，不需要新增一条规则。
 *
 * <p>真正的活在 job-service 里（读写 {@code job} 表、调采集端、JD 判定规则都在那边），
 * 本类只做转发 —— 与 {@code /api/admin/data-quality} 是同一个结构（管理端只透传，
 * 不在 admin-service 另写一套口径）。
 *
 * <h3>T113：不再是一个"会挂几分钟"的接口</h3>
 * 提交立刻回 <b>202 + {taskId, total}</b>，进度用 {@code GET /{taskId}} 轮询。
 * T112 那版同步跑 5 条要 344s，而前端 axios 全局超时只有 10 秒 —— 请求早就断了，
 * 服务端还在跑，用户看到的就是"点了没反应"。
 *
 * <h3>幂等</h3>
 * 重复调用不会新增行、不会覆盖已有 JD —— 已有的直接进 {@code skipped}。
 * 所以"跑到一半服务重启了"的正确处理是<b>再提交一次</b>，不是去库里手工改。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/jobs")
@RequiredArgsConstructor
public class AdminJobBackfillController {

    private final JobJdBackfillClient jobJdBackfillClient;

    /**
     * 提交批量补 JD 任务。
     *
     * <p>请求体二选一（字段说明见 job-service 的 {@code JdBackfillRequest}）：
     * <pre>
     * {"jobIds":[64,65]}
     * {"source":"boss","limit":10,"onlyMissing":true}
     * </pre>
     *
     * <p>返回：默认 <b>202</b> + {@code {taskId,total,status,pollUrl}}；
     * 显式 {@code "async": false} 时回 200 + {@code {requested,updated,skipped,notFound,failed,…}}。
     * <b>状态码原样透传 job-service 的</b>（用 ResponseEntity 接），不在这里统一改成 200 ——
     * 前端靠 202 判断"该去轮询了"。
     */
    @AuditAction(action = "JOB_JD_BACKFILL", level = "D", target = "JOB")
    @PostMapping("/backfill-jd")
    public ResponseEntity<Result<Map<String, Object>>> backfillJd(
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> payload = body == null ? Map.of() : body;
        log.info("[T113] 管理端提交 JD 批量回填：{}", payload);
        return jobJdBackfillClient.backfillJd(payload);
    }

    /**
     * 查任务进度。
     *
     * <p>前端每 2 秒调一次，直到 {@code status != "running"}。
     * 返回体原样透传：{@code {taskId,status,total,done,updated,skipped,notFound,failed,items[]}}。
     */
    @GetMapping("/backfill-jd/{taskId}")
    public Result<Map<String, Object>> backfillTask(@PathVariable String taskId) {
        return jobJdBackfillClient.backfillTask(taskId);
    }
}
