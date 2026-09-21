package com.smartrecruit.admin.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 管理端接口的身份与角色校验（T51/E2）。
 *
 * <p><b>为什么放在 admin-service 而不是网关</b>：
 * 网关（{@code gateway}）当前<b>不依赖 common 模块</b>，classpath 上没有 {@code JwtUtils} / jjwt，
 * 要在网关校验 JWT 就必须给它新增依赖（连带把 spring-security-core 一起带进去），
 * 改动面比"在 admin-service 加一个 Filter"大得多。而 {@code /api/admin/**} 在网关里
 * 只映射到 admin-service 一个服务（{@code RouteConfig} 里唯一一条），
 * 所以在这里拦，覆盖面与在网关拦等价 —— 而且<b>直接访问 8085 时也拦得住</b>，比网关更严。
 *
 * <p><b>校验规则</b>：
 * <ol>
 *   <li>无 {@code Authorization} 头或 token 解析不出 userId → 401；</li>
 *   <li>token 里 {@code role != "1"}（求职者）→ 403；</li>
 *   <li>role=1 → 放行。</li>
 * </ol>
 *
 * <p><b>传输状态码为什么用真的 401/403，而不是项目惯用的「HTTP 200 + body.code」</b>：
 * 这里是安全边界，不是业务分支。前端 {@code request.js} 的响应拦截器
 * 见到 HTTP 401 会清掉本地 token，正是"身份失效"该有的行为；
 * body 里仍然带上与全站一致的 {@code code/message/data}，
 * 所以两种口径（看 HTTP 状态、看 body.code）都能得到 401/403。
 *
 * <p><b>判断"是不是管理端路径"</b>放在 {@code shouldNotFilter} 里而不是用
 * {@code FilterRegistrationBean} 的 urlPatterns —— 后者写 {@code /api/admin/*}
 * 匹配不到 {@code /api/admin/spider/{id}/stop} 这种多段路径。
 */
@Slf4j
@Component
@Order(10)
@RequiredArgsConstructor
public class AdminAuthFilter extends OncePerRequestFilter {

    /** 网关转发时不做 StripPrefix，所以这里看到的就是原始的 /api/admin/... */
    private static final String ADMIN_PATH_PREFIX = "/api/admin/";

    private static final String ADMIN_ROLE = "1";

    private final ObjectMapper objectMapper;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path == null || !path.startsWith(ADMIN_PATH_PREFIX);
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

    /** 去掉 "Bearer " 前缀；没有这个头就返回 null（JwtUtils 解析 null 会返回 null，不会抛异常）。 */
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
