package com.smartrecruit.common.result;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.util.Set;

/**
 * 让 <b>HTTP 状态码跟着响应体里的 {@code code} 走</b>（T170）。
 *
 * <h3>这一单要解决的问题</h3>
 * 改前全项目只有两处让状态码与业务码对齐（{@code AdminJobOfflineSweepController} 的 409、
 * {@code ReleaseController} 的 400/413），其余一律 <b>HTTP 200 + body.code</b>。
 * 后果是 {@code curl -o /dev/null -w %{http_code}}、网关监控、日志告警全都看不出"这次失败了"——
 * 一个不存在的路径被 {@code @ExceptionHandler(Exception.class)} 兜成
 * {@code 200 {"code":500}}，连"接口不存在"这个最基本的事实都读不出来。
 *
 * <h3>为什么用 {@code ResponseBodyAdvice} 而不是工单里点名的 {@code @ResponseStatus} / {@code ResponseEntity}</h3>
 * 三者都能改状态码，但前两者的作用域都不对：
 * <ul>
 *   <li>{@code @ResponseStatus} 是<b>方法级常量</b>，一个处理方法是固定一个状态码。
 *       异常处理器要按不同异常回 400/404/405/415/429，一个方法只能挂一个注解 —— 用不了。</li>
 *   <li>{@code ResponseEntity} 要<b>逐个改返回值</b>。异常处理器只有 5 个方法，改起来不难；
 *       但真正决定"HTTP 永远是 200"的并不只是异常处理器 —— <b>控制器自己 return 的
 *       {@code Result.error(429, ...)} / {@code Result.error(403, ...)} 同样是 200</b>
 *       （T162 的 Feign 透传、投稿频控 429、标注配额 429 都在这条路上）。
 *       要用 ResponseEntity 就得把那些控制器全改一遍，每个方法多一层包装，
 *       且以后新写的控制器只要忘了包就退回 200 —— 约束靠自觉，不靠机制。</li>
 *   <li>本类把规则收敛成<b>一处</b>：<i>凡是从本服务出去的 {@code Result}，body 的 code 决定 HTTP 状态</i>。
 *       控制器、异常处理器、以后新加的接口，全都不用知道这件事。</li>
 * </ul>
 *
 * <h3>哪一段 code 会变成 HTTP 状态：只认"HTTP 语义码"</h3>
 * 本项目两套码混用：{@code ResultCode} 里既有 HTTP 语义码（400/401/403/404/429/500/503），
 * 也有<b>业务码 6xx–9xx</b>（{@code USER_NOT_FOUND=600}、{@code RESUME_NOT_FOUND=700}、
 * {@code JOB_ALREADY_EXISTS=801}…）。后者不是合法的 HTTP 状态码，硬塞进去只会制造
 * "HTTP 700"这种既不合协议、也没有任何中间件认识的怪物。
 * <p>所以只把下面这张白名单里的 code 映射成 HTTP 状态，其余<b>保持 200 不动</b>。
 * 这是本单刻意划的边界：业务码要不要改成 4xx/5xx 是<b>另一个决策</b>（会牵动前端每一处
 * {@code code === 600/700/801} 的判断），不在"修状态语义"这一单里顺手动。
 *
 * <h3>为什么信息通道要排除 {@code /internal/**} 与"带内部标记头的调用"</h3>
 * 服务之间的 Feign 调用走 {@code /internal/...}（{@code InternalJobController}、
 * {@code InternalAiController}），这条通道的契约是<b>"HTTP 200 + body.code 表达结果"</b>：
 * <ul>
 *   <li>Feign 默认的 {@code ErrorDecoder} 见到非 2xx 会直接抛 {@code FeignException}，
 *       响应体里那组数字（409 = 下架护栏拒绝、429 = 配额不足）会<b>先被吃掉</b>，
 *       调用方再也拿不到 {@code buildRejectMessage} 拼好的那句话；</li>
 *   <li>T162（下架护栏）、T163（配额对账）都在用这条通道判 409/429，
 *       改它会同时打断"护栏拒绝"和"额度不足"两条已有逻辑。</li>
 * </ul>
 * 对外那一层则由控制器<b>自己</b>把同值翻成真 409（见 {@code AdminJobOfflineSweepController}），
 * 两侧 code 一致、HTTP 语义只在最外层出现 —— 这样既不丢信息，又让 curl 看得懂。
 * <p><b>路径口径</b>：本仓库内部接口的实际前缀是 <b>{@code /internal/}</b>
 * （工单里写的是 {@code /api/internal/**}，代码里没有这个前缀，两个都排掉以防以后加）。
 *
 * <p><b>为什么还要靠一个请求头（这条是本单查出来的、工单没写到的）</b>：
 * "Feign 只能吃 200" 并不限于 {@code /internal/**} —— 仓库里有 11 个 Feign 方法打的是
 * <b>对外路径</b>，其中至少两条的<b>正常业务分支</b>就是靠 body code 表达的：
 * <ul>
 *   <li>{@code GET /api/job/admin/jobs/backfill-jd/{taskId}}：任务过期回 body.code=404
 *       （{@code JobJdBackfillClient} 的注释明写"本层原样透传，不重写状态码 ——
 *       重写会让'任务过期'看起来像接口故障"）；改成真 404 后 Feign 会抛异常，
 *       管理端轮询就会从"任务已过期"变成 500；</li>
 *   <li>{@code POST /api/job/admin/jobs/backfill-jd} 与 {@code /api/job/admin/crawl-budget/*}：
 *       额度不足回 body.code=429。</li>
 * </ul>
 * 按路径一条条排除不可维护（新加一个 Feign 端点就会静默回归），所以改按<b>调用方</b>判断：
 * 服务间的 Feign 客户端在 {@code FeignAuthPropagationInterceptor} 里统一打上
 * {@code X-SR-Feign-Call: 1}，本类见到这个头就保持 200+code 的老口径。
 * <p><b>这个头能不能被外部伪造</b>：能，但伪造它只能让"错误响应"退回改前的
 * {@code 200 + code} 形态 —— 那本来就是全站的行为，不涉及任何越权，所以不另做校验。
 */
@Slf4j
@RestControllerAdvice
public class ResultStatusAdvice implements ResponseBodyAdvice<Object> {

    /**
     * 服务间 Feign 调用的标记头。由各服务的 {@code FeignAuthPropagationInterceptor} 打上，
     * 见类注释「为什么还要靠一个请求头」。常量放在这里，是为了让"打标记"和"认标记"只有一个出处。
     */
    public static final String FEIGN_CALL_HEADER = "X-SR-Feign-Call";

    /**
     * 允许决定 HTTP 状态码的 code 白名单（HTTP 语义码）。
     *
     * <p>413/406/410 也列进来：它们同样是"协议层就有含义"的状态，
     * 现在没有接口用到，但放进来不会改变任何现有行为（没有这两个码就永远不触发）。
     */
    private static final Set<Integer> HTTP_SEMANTIC_CODES = Set.of(
            400, 401, 403, 404, 405, 406, 409, 410, 413, 415, 429, 500, 503);

    /** 内部通道前缀：命中即原样放行（HTTP 恒为 200，Feign 靠 body.code 判结果）。 */
    private static final String[] INTERNAL_PATH_PREFIXES = {"/internal/", "/api/internal/"};

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        // 不在这里过滤类型：body 的实际类型在 beforeBodyWrite 里判，
        // 因为异常处理器返回的是 Result<Void>、控制器可能返回 Result<Map>，泛型擦除后都只是 Result。
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body,
                                  MethodParameter returnType,
                                  MediaType selectedContentType,
                                  Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  ServerHttpRequest request,
                                  ServerHttpResponse response) {
        if (!(body instanceof Result<?> result)) {
            return body;
        }
        Integer code = result.getCode();
        // 200 不动：控制器可能已经用 ResponseEntity 显式设过 404/409（如 ReleaseController），
        // 这里若反向覆盖成 200 会把那些显式语义抹掉。
        if (code == null || code == 200) {
            return body;
        }
        String path = request.getURI().getPath();
        if (isInternalPath(path) || isFeignCall(request)) {
            return body;
        }
        if (!HTTP_SEMANTIC_CODES.contains(code)) {
            // 业务码（6xx–9xx）：保持 200，理由见类注释「只认 HTTP 语义码」。
            return body;
        }
        response.setStatusCode(HttpStatusCode.valueOf(code));
        log.debug("T170：body.code={} → HTTP {}（{} {}）", code, code, request.getMethod(), path);
        return body;
    }

    private static boolean isInternalPath(String path) {
        for (String prefix : INTERNAL_PATH_PREFIXES) {
            if (path.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /** 服务间 Feign 调用：保持 200+code 的老口径（理由见类注释）。 */
    private static boolean isFeignCall(ServerHttpRequest request) {
        String flag = request.getHeaders().getFirst(FEIGN_CALL_HEADER);
        return flag != null && !flag.isBlank();
    }
}
