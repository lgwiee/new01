package com.smartrecruit.admin.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.security.AdminOnlyAuthFilter;
import com.smartrecruit.common.security.UserStatusChecker;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * admin-service 的「仅管理员」端点清单（T51/E2 建、T54 改为复用 common 的实现）。
 *
 * <p><b>为什么改</b>：T51 在这里写了一个 {@code AdminAuthFilter} 守 {@code /api/admin/**}。
 * T54 要把同样的校验用到 user / job / resume 三个服务上，如果照抄就会变成
 * <b>四份</b>判定逻辑 —— 将来改一次口径要改四个地方，漏一个就是一处新暴露面。
 * 所以判定逻辑收进 {@link AdminOnlyAuthFilter}（common），
 * 本类只剩"我这个服务要保护哪些路径"这一行声明。
 *
 * <p><b>行为与改前完全一致</b>：同一个前缀 {@code /api/admin/**}、
 * 同一种判定（无 token → 401；role≠1 → 403）、
 * 同一种输出（真 HTTP 401/403 + body 里同值的 {@code code/message/data}）。
 *
 * <p><b>为什么放在本服务而不是网关</b>（沿用 T51 的结论）：网关不依赖 common，
 * classpath 上没有 {@code JwtUtils}，在网关校验就得给它新增依赖；
 * 而 {@code /api/admin/**} 在网关里只映射到 admin-service 一个服务，
 * 在这里拦覆盖面与在网关拦等价，且<b>直连 8085 时也拦得住</b>，比网关更严。
 */
@Configuration
public class SecurityConfig {

    @Bean
    public AdminOnlyAuthFilter adminOnlyAuthFilter(ObjectMapper objectMapper,
                                                   UserStatusChecker userStatusChecker) {
        return new AdminOnlyAuthFilter(objectMapper, List.of(
                // 不限方法：/api/admin/** 下所有端点都要求 role=1
                AdminOnlyAuthFilter.rule("*", "/api/admin/**")
        ), userStatusChecker);
    }
}
