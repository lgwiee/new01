package com.smartrecruit.resume.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.security.AdminOnlyAuthFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * resume-service 的「仅管理员」端点清单（T54/B）。
 *
 * <p><b>为什么是两条而不是工单里列的一条</b>：工单 §B 列了
 * {@code /api/resume/parse-summary}，但照它要求的"先做影响面自查"搜了一遍前端，
 * 发现 {@code views/admin/Dashboard.vue} 的 {@code loadTrendChart()} 里还调了
 * {@code getParseStats}（{@code /api/resume/parse-stats}，最近 N 天每日简历上传量），
 * 它与 parse-summary 是同一页面的同一批取数、同一种裸奔状态（求职者 token 也 200）。
 * 只修一条的话，求职者打开大盘仍能看到"简历上传趋势"那一半，§B 的目标就不成立。
 * 所以两条一并纳入 —— 这是自查的结论，不是额外加需求。
 *
 * <p><b>前端只有管理端在用</b>：全局搜 {@code getParseSummary} / {@code getParseStats}，
 * import 方只有 {@code views/admin/Dashboard.vue}。求职端不用这两条。
 *
 * <p><b>内部 Feign</b>：admin-service 的 {@code ResumeFeignClient} 调 parse-summary，
 * 由 {@code FeignAuthPropagationInterceptor} 透传管理员 token，管理端大盘照常。
 *
 * <p>判定逻辑在 {@link AdminOnlyAuthFilter}（common 模块），本类只声明路径。
 */
@Configuration
public class SecurityConfig {

    @Bean
    public AdminOnlyAuthFilter adminOnlyAuthFilter(ObjectMapper objectMapper) {
        return new AdminOnlyAuthFilter(objectMapper, List.of(
                // 解析概况：总数 / 成功 / 失败 / 解析中
                AdminOnlyAuthFilter.rule("GET", "/api/resume/parse-summary"),
                // 最近 N 天每日上传量（工单列出的是上面一条，这一条是自查补的，理由见类注释）
                AdminOnlyAuthFilter.rule("GET", "/api/resume/parse-stats")
        ));
    }
}
