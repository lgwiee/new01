package com.smartrecruit.match.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.security.AdminOnlyAuthFilter;
import com.smartrecruit.common.security.LoginRequiredAuthFilter;
import com.smartrecruit.common.security.UserStatusChecker;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * match-service 的「必须登录」端点清单（T68/§B）。
 *
 * <p><b>本服务此前没有 SecurityConfig</b>：T54/T56/T62/T67 一路都是把校验
 * <b>逐个手写在各 Controller 里</b>（{@code MatchController}、{@code ApplicationController}、
 * {@code NotificationController}、{@code QuestionController}、{@code StoryController}）。
 * 那套写法的成绩是真实的（本单实测 {@code /api/match/*}、{@code /api/notification/*}、
 * {@code /api/question/*} 的匿名访问都已经是 401），但它的<b>漏法是必然的</b>：
 * 只要某个 handler 忘了写，就没有任何东西兜底。实测确认了两处：
 * <ul>
 *   <li>{@code GET /api/application/options} —— 字典接口，方法签名里连
 *       {@code HttpServletRequest} 都没有，匿名 200；</li>
 *   <li>{@code GET /api/story/options} —— 同上，匿名 200。</li>
 * </ul>
 * 两者都不含用户数据（只是状态/来源/问题类型字典），所以<b>风险等级低</b>；
 * 但它们与同模块的 {@code /api/notification/options}、{@code /api/question/options}
 * （那两个已经要求登录）形成口径不一致 —— 答辩时"为什么这个字典要登录、那个不要"
 * 是没法回答的。本闸门把它们一次收平。
 *
 * <p><b>覆盖范围</b>：{@code /api/**}，即网关路由到本服务的五组前缀
 * （{@code /api/match}、{@code /api/application}、{@code /api/story}、
 * {@code /api/question}、{@code /api/notification}）。<b>白名单为空</b>：
 * 登录/注册/找回密码都在 user-service，本服务没有任何"登录前必须能进"的端点。
 *
 * <p><b>它不改变既有验收的结论，只改变"失败发生在哪一层"</b>：
 * 各 Controller 里原有的 401/403 分支一行未动，本闸门只是让<b>匿名</b>请求
 * 在过滤器阶段就拿到真 HTTP 401（body 里 code 同样是 401）。
 * 因此 T62/T67 的"无 token → 401、非本人 → 403"矩阵逐格不变，
 * T66 的"401 与 403 并存"也不变（403 仍由 Controller 判定产出）。
 *
 * <p><b>内部 Feign 调用</b>：本服务是<b>调用方</b>而不是被调方 ——
 * 六服务中没有任何服务通过 Feign 调 match-service（已逐个核对
 * admin-service / job-service / resume-service / user-service 的 client 包），
 * 所以不存在"内部链路被本闸门打成 401"的问题。
 * 反向（本服务调 resume/job/user）由 {@link FeignAuthPropagationInterceptor} 透传
 * 调用者本人的 token 解决，且本服务的业务端点已全部要求登录 ⇒ 透传时必然有 token。
 */
@Configuration
public class SecurityConfig {

    @Bean
    public LoginRequiredAuthFilter loginRequiredAuthFilter(ObjectMapper objectMapper,
                                                           UserStatusChecker userStatusChecker) {
        return new LoginRequiredAuthFilter(objectMapper,
                List.of(LoginRequiredAuthFilter.rule("*", "/api/**")),
                List.of(),
                userStatusChecker);
    }

    /**
     * T193 §C：公告发放/撤回/用户清单只允许 role=1。
     *
     * <p>与 admin-service 的 {@code /api/admin/**} 用**同一个** {@link AdminOnlyAuthFilter}
     * （common 里那把锁），不是新写一个过滤器：无 token → 401、role≠1 → 403 的行为逐字一致。
     * 两道闸门叠加：{@link LoginRequiredAuthFilter} 先挡匿名，本过滤器再挡非管理员。
     *
     * <p><b>为什么前缀是 /api/notification/admin/**</b>：网关已有
     * {@code /api/notification/** → match-service} 的路由，不需要改 RouteConfig；
     * 而"/api/notification/ 下只有读我的通知"这条语义仍然成立 —— 写操作全在 admin 子前缀下，
     * 一眼能看出权限等级不同。
     */
    @Bean
    public AdminOnlyAuthFilter adminOnlyAuthFilter(ObjectMapper objectMapper,
                                                   UserStatusChecker userStatusChecker) {
        return new AdminOnlyAuthFilter(objectMapper,
                List.of(AdminOnlyAuthFilter.rule("*", "/api/notification/admin/**")),
                userStatusChecker);
    }
}
