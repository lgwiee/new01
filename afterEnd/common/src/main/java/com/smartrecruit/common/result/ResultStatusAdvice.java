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

import java.util.Map;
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
 * <h3>哪一段 code 会变成 HTTP 状态：HTTP 语义码 + 已登记的业务码（T171 扩表）</h3>
 * 本项目两套码混用：{@code ResultCode} 里既有 HTTP 语义码（400/401/403/404/429/500/503），
 * 也有<b>业务码 6xx–9xx</b>（{@code USER_NOT_FOUND=600}、{@code RESUME_NOT_FOUND=700}、
 * {@code JOB_ALREADY_EXISTS=801}…）。后者不是合法的 HTTP 状态码，硬塞进去只会制造
 * "HTTP 700"这种既不合协议、也没有任何中间件认识的怪物。
 * <p>T170 时业务码一律保持 200，理由写的是"业务码要不要改成 4xx/5xx 是另一个决策"。
 * <b>T171 就是这个决策</b>：这些码的语义本来就是 4xx（密码错=认证失败、简历不存在=资源不存在、
 * 用户名占用=冲突），只是历史上借 200 这条通道传。现在按
 * {@link #BUSINESS_CODE_TO_HTTP} 逐条登记翻译，<b>body 里的 code 一律不动</b>：
 * 前端与 Feign 判断的是 code，改它才是真的破坏契约；改 HTTP 状态只影响监控与 curl。
 * <p>仍然<b>只翻登记过的码</b>，其余 6xx–9xx 保持 200 —— 渐进式，不赌未来新加的码。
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

    /**
     * 业务码 → HTTP 状态（T171）。
     *
     * <h3>为什么要一张显式表，而不是"6xx 一律 400、7xx 一律 404"这种按段推</h3>
     * 业务码的分段只是"模块归属"（6=用户、7=简历、8=职位、9=匹配），<b>不是语义</b>。
     * 同一个 6xx 段里既有"用户不存在"（404）也有"密码错误"（401）也有"用户已存在"（409）；
     * 同一个 7xx 段里 701（解析失败）该是 422、702（上传失败）该是 400。
     * 按段推会逼着以后新增的码去迁就段号，而按码登记只是多写一行 —— 选后者。
     *
     * <h3>逐条的理由（答辩会被问"凭什么是这个数"）</h3>
     * <ul>
     *   <li><b>600 用户不存在 / 700 简历不存在 / 800 职位不存在 / 900 匹配记录不存在 → 404</b>：
     *       "你指的那条资源不在"。这也是本项目"不泄露存在性"口径的延伸 ——
     *       900 在 match 侧被当成"没算过这条"，对外和"没有这条记录"是同一件事。</li>
     *   <li><b>602 密码错误 / 603 Token 过期 / 604 Token 无效 → 401</b>：
     *       三者都是"这次请求没有通过身份校验"。<b>刻意不发 {@code WWW-Authenticate} 头</b>：
     *       浏览器见到这个头会弹原生登录框，而本项目用的是页面内登录页，弹框只会让用户困惑。</li>
     *   <li><b>601 用户已存在 / 605 邮箱已注册 / 801 职位已存在 → 409</b>：
     *       "请求本身没问题，是和现有数据撞了"，用户改个名字就能成功，重试同一个请求永远不会成功。</li>
     *   <li><b>701 简历解析失败 → 422</b>：请求合法、服务也没坏，是<b>内容</b>处理不了
     *       （扫描件/加密 PDF）。这里最容易顺手写成 500，那正是本单要消灭的那种"用户传了个坏文件
     *       被记成服务器故障"。</li>
     *   <li><b>702 简历上传失败 → 400</b>：文件本身不合格（格式/大小），属于请求有误。</li>
     * </ul>
     *
     * <p><b>没登记的码保持 200</b>（例如 901 匹配计算失败 —— 那确实更接近"我们没算出来"，
     * 但在没有明确产品口径前，保持 T170 的行为比猜一个 5xx 更安全）。
     */
    private static final Map<Integer, Integer> BUSINESS_CODE_TO_HTTP = Map.ofEntries(
            Map.entry(600, 404),   // USER_NOT_FOUND       用户不存在
            Map.entry(601, 409),   // USER_ALREADY_EXISTS  用户已存在
            Map.entry(602, 401),   // PASSWORD_ERROR       密码错误
            Map.entry(603, 401),   // TOKEN_EXPIRED        Token 已过期
            Map.entry(604, 401),   // TOKEN_INVALID        Token 无效
            Map.entry(605, 409),   // EMAIL_ALREADY_EXISTS 邮箱已被注册
            Map.entry(606, 403),   // USER_DISABLED        账号已被禁用（T222：身份成立但被拒）
            Map.entry(700, 404),   // RESUME_NOT_FOUND     简历不存在
            Map.entry(701, 422),   // RESUME_PARSE_ERROR   简历解析失败
            Map.entry(702, 400),   // RESUME_UPLOAD_ERROR  简历上传失败
            Map.entry(800, 404),   // JOB_NOT_FOUND        职位不存在
            Map.entry(801, 409),   // JOB_ALREADY_EXISTS   职位已存在
            Map.entry(900, 404),   // MATCH_NOT_FOUND      匹配记录不存在
            Map.entry(902, 409)    // APPLY_GREETING_CHANGED 文案已更新（T222：确认的那份过期了）
    );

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
            // T171 的关键一条：业务码改成 4xx 之后，这条豁免比以前更重要。
            // 例如 backfill-jd 的"任务已过期"回 body.code=404，若 Feign 调用方收到真 404，
            // Feign 的默认 ErrorDecoder 会抛 FeignException，body 里那句
            // "任务只保留最近 N 个…"会被吃掉，管理端轮询从"任务已过期"变成 500。
            return body;
        }
        if (HTTP_SEMANTIC_CODES.contains(code)) {
            response.setStatusCode(HttpStatusCode.valueOf(code));
            log.debug("T170：body.code={} → HTTP {}（{} {}）", code, code, request.getMethod(), path);
            return body;
        }
        Integer mapped = BUSINESS_CODE_TO_HTTP.get(code);
        if (mapped == null) {
            // 未登记的业务码（6xx–9xx 里没在上表出现的）：保持 200，理由见类注释。
            return body;
        }
        response.setStatusCode(HttpStatusCode.valueOf(mapped));
        log.debug("T171：业务码 {} → HTTP {}（{} {}）", code, mapped, request.getMethod(), path);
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
