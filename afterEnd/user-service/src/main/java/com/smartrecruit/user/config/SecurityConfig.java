package com.smartrecruit.user.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.security.AdminOnlyAuthFilter;
import com.smartrecruit.common.security.LoginRequiredAuthFilter;
import com.smartrecruit.common.security.UserStatusChecker;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * user-service 的「仅管理员」端点清单（T54/A）。
 *
 * <p><b>被保护的这两个端点原本完全不读 Authorization</b> —— 任何人拼一个
 * {@code PUT /api/user/3/blacklist} 就能拉黑 3 号用户，
 * {@code DELETE /api/user/3} 就能把 3 号删掉。T51 的自查表把它们列在了
 * "比已修掉的任何一条都严重"的位置：前面几条 IDOR 只是"能看"，这两条是"能改数据"。
 *
 * <p><b>为什么规则里写 {@code /api/user/*} 而不是 {@code /api/user/**}</b>：
 * 单段 {@code *} 只匹配 {@code /api/user/3} 这一层，不会把
 * {@code /api/user/3/blacklist}（两段）也吸进来 —— 后者由规则一单独按 PUT 匹配，
 * 这样"删除用户"和"改邮箱/改密码"不会被同一条规则误伤。
 *
 * <p><b>管理端页面会不会被打断</b>：不会。前端 {@code api/admin.js} 的
 * {@code blacklistUser} / {@code deleteUser} 由 {@code request.js} 统一带上
 * 管理员 token（{@code admin@example.com}，role=1），命中"role=1 → 放行"这一支。
 *
 * <p><b>内部 Feign 调用</b>：admin-service 的 {@code UserFeignClient} 也会调
 * {@code PUT /api/user/{id}/blacklist}。admin-service 已装
 * {@code FeignAuthPropagationInterceptor}，会把管理员自己的 token 透传过来，
 * 所以 {@code PUT /api/admin/users/{id}} → Feign → 本接口的链路照常。
 *
 * <p><b>校验逻辑不在这里</b>：判定逻辑在 {@link AdminOnlyAuthFilter}（common 模块），
 * 本类只声明"哪些路径要保护"，避免四个服务各写一份判定。
 */
@Configuration
public class SecurityConfig {

    @Bean
    public AdminOnlyAuthFilter adminOnlyAuthFilter(ObjectMapper objectMapper,
                                                   UserStatusChecker userStatusChecker) {
        return new AdminOnlyAuthFilter(objectMapper, List.of(
                // 拉黑 / 取消拉黑：只有管理员能做
                AdminOnlyAuthFilter.rule("PUT", "/api/user/*/blacklist"),
                // 删除用户：只有管理员能做
                AdminOnlyAuthFilter.rule("DELETE", "/api/user/*"),
                // T54/C-1：全站用户名 + 邮箱。这是全站最大的一块 PII 面，
                // 原来不带任何身份就能拉走全部 49 个账号的邮箱。
                // 使用方只有管理端（页面 SeekerManage.vue 的 getSeekerList）
                // 与 admin-service 的内部 Feign（透传管理员 token），求职端不用。
                AdminOnlyAuthFilter.rule("GET", "/api/user/list")
        ), userStatusChecker);
    }

    /**
     * 「必须登录」闸门（T68/§B）：{@code /api/user/**} 除白名单外一律要求有效身份。
     *
     * <p><b>为什么需要它（本服务的具体缺口）</b>：T54/A 只收掉了
     * {@code PUT /api/user/{id}/blacklist}、{@code DELETE /api/user/{id}}、
     * {@code GET /api/user/list} 三条"仅管理员"的。其余端点靠 Controller 里手写校验，
     * 于是 {@code GET /api/user/info} 这类端点匿名调用会走到
     * {@code getUserInfo(null)} ⇒ 实测返回 {@code code=500「用户不存在」} ——
     * 既不是 401（口径错），也把"没登录"误报成了"这个用户不存在"。
     * 本类把整个 {@code /api/user/**} 收成"先登录"，口径就统一了。
     *
     * <p><b>白名单为什么恰好是这九个</b>：它们是"登录前必须能进"的页所依赖的端点
     * —— 登录、注册、第三方登录回调、忘记密码（发信/验票/重置 × 两条通道）。
     * 少放一个会直接弄断找回密码或 OAuth 链路；多放一个就是自己开口子。
     * 逐个核对过前端 {@code api/user.js}：只有这几个被 Login / ForgotPassword /
     * ResetPassword / OAuthCallback 四个页面使用，其余全部出现在已登录页面里。
     * <p>T174 之后是 6 + 3：链接通道三条，验证码通道三条（{@code /code}、
     * {@code /verify-code}、{@code /confirm-by-code}）。
     *
     * <p><b>内部 Feign 调用</b>：admin-service 的 {@code UserFeignClient} 调
     * {@code /api/user/list} 与 {@code /api/user/{id}/blacklist}，由
     * {@code FeignAuthPropagationInterceptor} 透传管理员自己的 token，链路照常。
     */
    @Bean
    public LoginRequiredAuthFilter loginRequiredAuthFilter(ObjectMapper objectMapper,
                                                           UserStatusChecker userStatusChecker) {
        return new LoginRequiredAuthFilter(objectMapper,
                // 保护面：网关对外暴露的整个业务前缀
                List.of(LoginRequiredAuthFilter.rule("*", "/api/**")),
                // 白名单：登录前必须能进的端点（见 javadoc）
                List.of(
                        LoginRequiredAuthFilter.rule("POST", "/api/user/login"),
                        LoginRequiredAuthFilter.rule("POST", "/api/user/register"),
                        LoginRequiredAuthFilter.rule("POST", "/api/user/oauth/gitee"),
                        LoginRequiredAuthFilter.rule("POST", "/api/user/reset/send"),
                        LoginRequiredAuthFilter.rule("GET", "/api/user/reset/verify"),
                        LoginRequiredAuthFilter.rule("POST", "/api/user/reset/confirm"),
                        // ── T174：验证码通道的三个端点 ────────────────────────────────
                        // 必须加在这里，而且**只能**加在这里：用户走找回密码时一定是未登录状态，
                        // 漏掉一条就会被上面的 /api/** 闸门退回 401 —— 表现为"点了获取验证码没反应"，
                        // 因为前端拿到的 code 是 401 而不是后端那句「若该邮箱已注册…」。
                        // 这三条本身的安全性由业务层保证（60 秒频控 / 5 次上限 / 一次性票），
                        // 不依赖登录态 —— 与链接通道的三条是同一个理由。
                        LoginRequiredAuthFilter.rule("POST", "/api/user/reset/code"),
                        LoginRequiredAuthFilter.rule("POST", "/api/user/reset/verify-code"),
                        LoginRequiredAuthFilter.rule("POST", "/api/user/reset/confirm-by-code")
                ), userStatusChecker);
    }
}
