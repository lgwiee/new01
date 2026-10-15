package com.smartrecruit.gateway.config;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.nio.charset.StandardCharsets;

/**
 * 拦截<b>结构非法</b>的 {@code Origin} 请求头，在它炸进 Spring 的 CORS 处理之前就挡掉。
 *
 * <p><b>T80 / P0-2 修的是什么（实测复现过）</b>：
 * 发一个 {@code Origin: http://127.0.0.1:notaport}（端口不是整数），网关返回
 * <b>HTTP 500</b>，而且响应体里带完整 Java 堆栈。栈底是
 * <pre>
 *   CorsWebFilter → DefaultCorsProcessor → CorsUtils.isCorsRequest → isSameOrigin
 *     → HierarchicalUriComponents.getPort  →  IllegalStateException
 * </pre>
 * 两条要命的性质：
 * <ol>
 *   <li><b>炸在白名单判定之前</b>：{@link CorsConfig} 那套"不在名单里就 403、且不回 ACAO"
 *       的逻辑根本没机会执行。也就是说这不是越权（没有 ACAO 泄漏），
 *       而是<b>健壮性 + 信息泄露</b>：任何人都能稳定地刷出 500 和一份堆栈。</li>
 *   <li><b>经 nginx 公网可达</b>：实测 {@code curl -H "Origin: ..."} 打 8088 同样 500，
 *       而且<b>普通 GET</b>（本应 401）也会 500。</li>
 * </ol>
 *
 * <p><b>为什么必须放在网关这一层，而不是只靠 nginx 那行 if</b>：
 * nginx 只在"请求走 nginx"时生效。T51 之后网关虽然只监听 127.0.0.1，
 * 但那只是绑定地址约束，不是鉴权；一旦有人绕过 nginx 直连
 * （本机其他进程、容器网络、或将来改了绑定），网关自己必须站得住。
 * 反过来也成立：nginx 那行是<b>第一道</b>，能更早地挡掉，两者都留着。
 *
 * <p><b>判据口径（与 T79/F5 一致）</b>：结构非法 ⇒ 当作"来源不被允许" ⇒ <b>403 且不写任何
 * CORS 响应头</b>。注意这里只拦<b>结构非法</b>的 Origin；"结构合法但不在白名单"
 * 仍然交给 {@link CorsConfig} 处理，避免两处逻辑打架。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class MalformedOriginFilter implements WebFilter {

    /** 与项目 Result 包络同形，避免前端拿到一个无法解析的响应体。 */
    private static final byte[] FORBIDDEN_BODY =
            "{\"code\":403,\"message\":\"Forbidden\",\"data\":null}".getBytes(StandardCharsets.UTF_8);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String origin = exchange.getRequest().getHeaders().getOrigin();

        // 没带 Origin：不是跨域请求（或同源请求），直接放行 —— 绝大多数正常流量走这条
        if (origin == null || origin.isBlank()) {
            return chain.filter(exchange);
        }
        if (isWellFormedOrigin(origin)) {
            return chain.filter(exchange);
        }

        // ⚠️ 落日志前先压掉换行：Origin 是攻击者完全可控的输入，
        //    原样写进日志可以伪造出"看起来像真的"的多行日志条目（log injection）。
        String safe = sanitize(origin);

        // ── 口径分两种情况，这是本单验收标准里最容易做错的分支 ──────────────
        //
        //   OPTIONS（预检）⇒ **403**：预检是浏览器为了跨域而专门发的探测请求，
        //     带一个结构非法的 Origin 来预检，本身就是异常信号 ⇒ 直接拒绝，
        //     且**不回任何 CORS 响应头**（不给凭证、不反射来源）。
        //
        //   其他方法（GET/POST/...）⇒ **把 Origin 头摘掉后放行**。
        //     为什么不是也回 403：畸形 Origin 属于"CORS 语义"层面的问题，
        //     它不该改变一个普通请求的**鉴权结果**。摘掉这个头之后，请求回到
        //     "没带 Origin"的正常路径 ⇒ 匿名调 /api/** 自然回 401（而不是 500）。
        //     这也正是工单 §B 的判据：OPTIONS→403、普通 GET→401。
        //   ⚠️ 必须摘掉而不能"视而不见"：CorsUtils.isCorsRequest() 只要看到
        //     Origin 头就会去解析它，留着就照样炸。
        if (HttpMethod.OPTIONS.equals(exchange.getRequest().getMethod())) {
            log.warn("已拒绝结构非法的 Origin 预检请求：origin={} method=OPTIONS", safe);
            exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
            exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
            // 刻意不写 Access-Control-Allow-Origin：拒绝就是拒绝，不给任何凭证
            return exchange.getResponse()
                    .writeWith(Mono.just(exchange.getResponse().bufferFactory().wrap(FORBIDDEN_BODY)));
        }

        log.warn("请求带的 Origin 头结构非法，已摘除后放行：origin={} method={} uri={}",
                safe, exchange.getRequest().getMethod(), exchange.getRequest().getURI().getPath());
        ServerHttpRequest stripped = exchange.getRequest().mutate()
                .headers(h -> h.remove("Origin"))
                .build();
        return chain.filter(exchange.mutate().request(stripped).build());
    }

    /**
     * 判断 Origin 是否结构合法。
     *
     * <p>刻意不直接用 {@code URI.create(...)} 的结果兜全部：Java 的 {@link URI} 对
     * {@code http://host:notaport} 这类<b>不抛异常</b>，而是把它降级成
     * "registry-based authority"（{@code getHost()} 返回 null、{@code getPort()} 返回 -1）。
     * 所以这里既看 host，也自己再校验一次端口片段 —— 只靠 try/catch 会漏。
     */
    private static boolean isWellFormedOrigin(String origin) {
        try {
            URI uri = URI.create(origin);

            // "null" 是一个合法的 CORS 值（file:// 页面、沙箱 iframe 会发它），
            // 但它 scheme 为空 ⇒ 这里判非法 ⇒ 403。与 T79 实测行为一致（当时也是 403、无 ACAO）。
            String scheme = uri.getScheme();
            if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
                return false;
            }

            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return false;   // 端口非法时 URI 会降级，host 变 null —— 这条正是本单的关键分支
            }

            // 端口片段：要么没有，要么必须是纯数字。
            // 用 lastIndexOf(':') 而不是只看 ':' 是否存在，兼容 IPv6 形式 [::1]:8080。
            String authority = uri.getRawAuthority();
            if (authority != null) {
                int idx = authority.lastIndexOf(':');
                if (idx >= 0 && idx < authority.length() - 1) {
                    String portPart = authority.substring(idx + 1);
                    if (!portPart.chars().allMatch(Character::isDigit)) {
                        return false;
                    }
                }
            }
            return true;
        } catch (IllegalArgumentException e) {
            // URI.create 对含空格/控制字符等输入会抛这个
            return false;
        }
    }

    private static String sanitize(String s) {
        if (s == null) {
            return "";
        }
        String out = s.replaceAll("[\\r\\n\\t]", " ");
        return out.length() > 200 ? out.substring(0, 200) + "…(截断)" : out;
    }

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(MalformedOriginFilter.class);
}
