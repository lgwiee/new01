package com.smartrecruit.admin.client;

import com.smartrecruit.admin.config.JdBackfillFeignConfig;
import com.smartrecruit.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

/**
 * 存量 JD 批量回填的 Feign 客户端（T112/B 建立，T113 加进度查询）。
 *
 * <h3>为什么单开一个客户端，而不是往 {@link JobFeignClient} 里加一个方法</h3>
 * 因为只有这一条链路在同步模式下需要 30 分钟的读超时（理由见 {@link JdBackfillFeignConfig}）。
 * Feign 的超时只能按<b>客户端</b>（contextId）配，加在 {@code JobFeignClient} 上等于
 * 把所有 job-service 调用都放宽到 30 分钟 —— 那是把一条慢接口的代价摊给全部接口。
 *
 * <h3>{@code contextId} 为什么必须写</h3>
 * 两个客户端都叫 {@code job-service}；不写 contextId 时 Spring 会按服务名注册配置，
 * 两个客户端的配置会互相覆盖（甚至直接报 bean 冲突）。
 *
 * <h3>T113：为什么返回 {@code ResponseEntity} 而不是裸 {@code Result}</h3>
 * 因为提交接口现在回 <b>HTTP 202</b>（受理）。用裸 {@code Result} 拿不到状态码，
 * admin-service 就只能一律回 200，"202 已受理"这个语义在这一层被抹掉了 ——
 * 而它恰恰是前端用来区分"已受理，去轮询"与"同步跑完，直接拿结果"的依据。
 *
 * <h3>鉴权</h3>
 * 不显式声明 {@code Authorization} 参数：这条链路<b>始终在请求线程里</b>
 * （管理员点了才调），{@code FeignAuthPropagationInterceptor} 能把
 * 管理员自己的 token 透传下去。job-service 那边对 {@code /api/job/admin/jobs/backfill-jd}
 * 与 {@code .../{taskId}} 都有 admin-only 规则，透传的是调用者本人身份，权限没有放宽。
 */
@FeignClient(name = "job-service",
        contextId = "jobJdBackfillClient",
        configuration = JdBackfillFeignConfig.class)
public interface JobJdBackfillClient {

    /**
     * 转发回填请求。
     *
     * <p>body 用 {@code Map} 而不是在 admin-service 再定义一份 DTO：本层只做转发，
     * 回填的字段语义完全属于 job-service。多定义一份 DTO 就意味着以后加参数要改两处，
     * 而漏改一处的表现是"参数被静默丢掉"（Jackson 忽略未知字段，不报错）。
     *
     * <p>两条路径共用这一个方法：
     * <ul>
     *   <li>默认（异步）→ job-service 回 202 + {@code {taskId,total,pollUrl}}；</li>
     *   <li>body 里 {@code "async": false} → 回 200 + 完整结果（老行为）。</li>
     * </ul>
     */
    @PostMapping("/api/job/admin/jobs/backfill-jd")
    ResponseEntity<Result<Map<String, Object>>> backfillJd(@RequestBody Map<String, Object> body);

    /**
     * 查任务进度（T113）。
     *
     * <p>返回 {@code {taskId,status,total,done,updated,skipped,notFound,failed,items[]}}。
     * 任务不存在/已过期时 job-service 回 <b>HTTP 200 + body.code=404</b>（本项目主口径），
     * 本层原样透传，不重写状态码 —— 重写会让"任务过期"看起来像接口故障。
     */
    @GetMapping("/api/job/admin/jobs/backfill-jd/{taskId}")
    Result<Map<String, Object>> backfillTask(@PathVariable("taskId") String taskId);
}
