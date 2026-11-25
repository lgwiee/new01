package com.smartrecruit.resume.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.security.AdminOnlyAuthFilter;
import com.smartrecruit.common.security.LoginRequiredAuthFilter;
import com.smartrecruit.common.security.UserStatusChecker;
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
    public AdminOnlyAuthFilter adminOnlyAuthFilter(ObjectMapper objectMapper,
                                                   UserStatusChecker userStatusChecker) {
        return new AdminOnlyAuthFilter(objectMapper, List.of(
                // 解析概况：总数 / 成功 / 失败 / 解析中
                AdminOnlyAuthFilter.rule("GET", "/api/resume/parse-summary"),
                // 最近 N 天每日上传量（工单列出的是上面一条，这一条是自查补的，理由见类注释）
                AdminOnlyAuthFilter.rule("GET", "/api/resume/parse-stats")
        ), userStatusChecker);
    }

    /**
     * 「必须登录」闸门（T68/§B）：{@code /api/resume/**} 全部要求有效身份，<b>白名单为空</b>。
     *
     * <p><b>为什么一个是白名单都不给</b>：简历服务没有任何"登录前必须能进"的页 ——
     * 登录、注册、找回密码都在 user-service。所以这里可以取最严的口径。
     *
     * <p><b>本服务实测到的两个缺口（本单靶点）</b>：
     * <ul>
     *   <li>{@code POST /api/resume/upload}：匿名 multipart 实测越过鉴权走到
     *       {@code INSERT INTO resume}，靠 DB 的 NOT NULL 才报错（并回显原始 SQL）；</li>
     *   <li>{@code GET /api/resume/list}：匿名实测 {@code code=200} + 空数组 ——
     *       没有数据泄露（拿不到 userId 就查不到行），但"未登录却拿 200"这个口径本身是错的，
     *       巡检脚本无法据此判断鉴权是否生效。</li>
     * </ul>
     * 加上本闸门后两者都变成真 HTTP 401。
     *
     * <p><b>内部 Feign 调用</b>：match-service 的 {@code ResumeFeignClient}
     * 走 {@code GET /api/resume/{id}}；admin-service 的走
     * {@code /api/resume/admin/list} 与 {@code /api/resume/parse-summary}。
     * 两者都有 {@code FeignAuthPropagationInterceptor} 透传调用者自己的 token，
     * 且发起方（推荐/解读/管理端大盘）本身要求登录，所以链路照常，
     * <b>下游权限没有被放宽</b>（match 仍只能读到"本人"的简历）。
     */
    @Bean
    public LoginRequiredAuthFilter loginRequiredAuthFilter(ObjectMapper objectMapper,
                                                           UserStatusChecker userStatusChecker) {
        return new LoginRequiredAuthFilter(objectMapper,
                List.of(LoginRequiredAuthFilter.rule("*", "/api/**")),
                List.of(),
                userStatusChecker);
    }
}
