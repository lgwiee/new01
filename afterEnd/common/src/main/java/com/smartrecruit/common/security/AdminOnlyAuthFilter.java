package com.smartrecruit.common.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/**
 * 「仅管理员可访问」的通用过滤器（T54/A、B、C）。
 *
 * <p><b>为什么把它放进 common 而不是每个服务各写一份</b>：
 * T51 只在 admin-service 写了一个 {@code AdminAuthFilter} 守 {@code /api/admin/**}。
 * T54 要保护的接口分散在 <b>四个服务</b>里（user / job / resume / admin），
 * 如果照抄四份，将来改口径（比如管理员角色值、返回体格式）就要改四个地方，
 * 漏一个就是一处新的暴露面 —— 这在答辩时是很难解释的。所以这里收成一份，
 * 各服务只负责<b>声明自己要保护哪些路径</b>。
 *
 * <p><b>为什么是 Filter 而不是在每个 Controller 方法里判</b>：
 * 受保护的这些端点（{@code PUT /api/user/{id}/blacklist}、{@code DELETE /api/user/{id}}）
 * 原本<b>压根不读 Authorization</b>，也就是说"忘记写校验"这件事已经发生过一次。
 * 挂在 Filter 上意味着：新增端点时哪怕忘了写，只要路径被规则覆盖就仍然拦得住，
 * 不依赖"写代码的人记得"。
 *
 * <p><b>校验规则</b>：
 * <ol>
 *   <li>无 {@code Authorization} 头或 token 解析不出 userId → <b>401</b>；</li>
 *   <li>token 里 {@code role != "1"}（求职者）→ <b>403</b>；</li>
 *   <li>role=1 → 放行。</li>
 * </ol>
 *
 * <p><b>传输状态码为什么用真的 401/403，而不是项目惯用的「HTTP 200 + body.code」</b>：
 * 与 T51 的 {@code /api/admin/**} 保持同一口径。这里是安全边界而不是业务分支，
 * 前端 {@code request.js} 的响应拦截器见到 HTTP 401 会清掉本地 token，
 * 正是"身份失效"该有的行为；body 里仍然带上与全站一致的 {@code code/message/data}，
 * 所以两种口径（看 HTTP 状态、看 body.code）都能得到 401/403。
 *
 * <p><b>内部 Feign 调用怎么办</b>：加了 role=1 之后，admin-service 通过 Feign
 * 调这些接口时如果不带身份就会 403。T51 已经在 admin-service / match-service 装了
 * {@code FeignAuthPropagationInterceptor}（把调用者自己的 token 透传下去），
 * 管理员请求会带着管理员 token 过来，因此管理端链路照常。
 * 判据：<b>透传的是调用者自己的身份，下游仍然按 role=1 判定，权限没有被放宽</b>。
 *
 * <p><b>使用方式</b>（各服务的 {@code @Configuration} 里注册一个 bean）：
 * <pre>{@code
 * @Bean
 * public AdminOnlyAuthFilter adminOnlyAuthFilter(ObjectMapper om) {
 *     return new AdminOnlyAuthFilter(om, List.of(
 *         AdminOnlyAuthFilter.rule("PUT",    "/api/user/&#42;/blacklist"),
 *         AdminOnlyAuthFilter.rule("DELETE", "/api/user/&#42;")));
 * }
 * }</pre>
 */
@Slf4j
public class AdminOnlyAuthFilter extends OncePerRequestFilter implements Ordered {

    /** 管理员角色值。与 {@code sys_user.role}、JWT 里的 {@code role} claim 一致。 */
    public static final String ADMIN_ROLE = "1";

    /**
     * 一条保护规则。
     *
     * @param method  HTTP 方法大写（{@code PUT}/{@code DELETE}/{@code GET}…）；
     *                {@code null} 或 {@code "*"} 表示不限方法
     * @param pattern Ant 风格路径（{@code *} 单段、{@code **} 多段）。
     *                写成 {@code /api/user/*} 而不是 {@code /api/user/**}，
     *                是为了不把 {@code /api/user/list/x} 这种多段路径也纳进来
     */
    public record Rule(String method, String pattern) {
    }

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private final ObjectMapper objectMapper;

    private final List<Rule> rules;

    public AdminOnlyAuthFilter(ObjectMapper objectMapper, List<Rule> rules) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.rules = List.copyOf(Objects.requireNonNull(rules, "rules"));
    }

    /** 便捷工厂：{@code rule("PUT", "/api/user/&#42;/blacklist")}。 */
    public static Rule rule(String method, String pattern) {
        return new Rule(method, pattern);
    }

    /** 与 T51 的 {@code AdminAuthFilter} 保持同一个顺序，避免与既有过滤器抢先后。 */
    @Override
    public int getOrder() {
        return 10;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !isProtected(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String token = resolveToken(request);
        Long userId = JwtUtils.getUserId(token);
        if (userId == null) {
            log.warn("管理端接口被未授权访问：{} {}（无有效 token）",
                    request.getMethod(), request.getRequestURI());
            writeJson(response, HttpServletResponse.SC_UNAUTHORIZED,
                    ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
            return;
        }

        String role = JwtUtils.getRole(token);
        if (!ADMIN_ROLE.equals(role)) {
            log.warn("管理端接口被非管理员访问：{} {}（userId={}, role={}）",
                    request.getMethod(), request.getRequestURI(), userId, role);
            writeJson(response, HttpServletResponse.SC_FORBIDDEN,
                    ResultCode.FORBIDDEN.getCode(), ResultCode.FORBIDDEN.getMessage());
            return;
        }

        chain.doFilter(request, response);
    }

    /** 当前请求的「方法 + 路径」是否命中任意一条保护规则。 */
    private boolean isProtected(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return false;
        }
        String method = request.getMethod();
        for (Rule rule : rules) {
            boolean methodHit = rule.method() == null
                    || "*".equals(rule.method())
                    || rule.method().equalsIgnoreCase(method);
            if (methodHit && PATH_MATCHER.match(rule.pattern(), uri)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 去掉 {@code "Bearer "} 前缀；没有这个头就返回 null。
     *
     * <p>{@code JwtUtils} 解析 null 会返回 null 而不是抛异常，所以这里不需要 try-catch。
     */
    private String resolveToken(HttpServletRequest request) {
        String header = request.getHeader(JwtUtils.HEADER_NAME);
        if (header == null || header.isBlank()) {
            return null;
        }
        if (header.startsWith(JwtUtils.TOKEN_PREFIX)) {
            return header.substring(JwtUtils.TOKEN_PREFIX.length());
        }
        return header;
    }

    private void writeJson(HttpServletResponse response, int httpStatus, Integer code, String message)
            throws IOException {
        response.reset();
        response.setStatus(httpStatus);
        response.setContentType("application/json;charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(), new Result<>(code, message, null));
    }
}
