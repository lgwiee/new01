package com.smartrecruit.user.controller;

import com.smartrecruit.common.audit.annotation.AuditAction;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.user.dto.ChangePasswordRequest;
import com.smartrecruit.user.dto.LoginRequest;
import com.smartrecruit.user.dto.OauthStatusResponse;
import com.smartrecruit.user.dto.RegisterRequest;
import com.smartrecruit.user.dto.UpdateEmailRequest;
import com.smartrecruit.user.dto.UpdateUsernameRequest;
import com.smartrecruit.user.dto.UserInfoResponse;
import com.smartrecruit.user.dto.UserStatusRequest;
import com.smartrecruit.user.dto.VerifyPasswordRequest;
import com.smartrecruit.user.exception.EmailAlreadyExistsException;
import com.smartrecruit.user.service.GiteeOAuthService;
import com.smartrecruit.user.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/user")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;
    private final GiteeOAuthService giteeOAuthService;

    @PostMapping("/login")
    public Result<Map<String, String>> login(@RequestBody LoginRequest request) {
        String token = userService.login(request);
        Map<String, String> result = new HashMap<>();
        result.put("token", token);
        return Result.success(result);
    }

    @PostMapping("/register")
    public Result<Map<String, String>> register(@RequestBody RegisterRequest request,
                                                HttpServletRequest httpRequest) {
        try {
            String token = userService.register(request, clientIp(httpRequest));
            Map<String, String> result = new HashMap<>();
            result.put("token", token);
            return Result.success(result);
        } catch (com.smartrecruit.user.exception.RegisterRateLimitedException e) {
            // 只接这一种异常，理由与 T78 投稿一致：429 是"我们主动拒绝受理"，
            // 不是"参数写错了"(400) 也不是"服务器坏了"(500)。
            // ⚠️ 回的是 HTTP 200 + body.code=429，**不是**真实 HTTP 429：
            // 前端 axios 拦截器只对 HTTP ≥400 走 reject，走主口径才能把
            // "注册太频繁，请 X 分钟后再试"这句话原样显示到页面上。
            log.warn("注册被频控拦下：ip={}, reason={}", clientIp(httpRequest), e.getMessage());
            return Result.error(ResultCode.TOO_MANY_REQUESTS.getCode(), e.getMessage());
        } catch (EmailAlreadyExistsException e) {
            // ── T80/P1-a：邮箱已存在 → 605，不再谎报 500 ──────────────────
            // 改前这里没有 catch，异常被 common 的 GlobalExceptionHandler 兜成
            // Result.error(message) → code=500。现在精确回 605。
            //
            // ⚠️ 刻意**不打印邮箱原文**：注册接口是匿名的，任何人都能拿任意邮箱来探活，
            // 日志里落明文等于帮攻击者攒一份"已注册邮箱清单"（撞库/钓鱼的现成素材）。
            // 只记 IP 就足够排查"同一个出口地址在扫号"。
            log.info("注册命中已占用邮箱：ip={}, code={}", clientIp(httpRequest), e.getResultCode().getCode());
            return Result.error(e.getResultCode().getCode(), e.getMessage());
        }
    }

    /**
     * 从请求里取出客户端 IP（T79/F6 注册频控的计数键）。
     *
     * <p><b>为什么不能直接用 {@code request.getRemoteAddr()}</b>：
     * 走 nginx（8088）部署时，网关看到的 remoteAddr 永远是 nginx 自己的 127.0.0.1 ——
     * 那样全站用户会挤在同一个"127.0.0.1"桶里，第一个人注册 3 次之后，
     * 所有人都注册不了。这是本类改动里最容易踩的坑。
     *
     * <p><b>取值顺序</b>：
     * <ol>
     *   <li>{@code X-Real-IP} —— nginx 里配的是 {@code proxy_set_header X-Real-IP $remote_addr}，
     *       它是<b>无条件覆盖</b>客户端传来的同名头，所以经过 nginx 时这个值是<b>可信的</b>；</li>
     *   <li>{@code X-Forwarded-For} 的第一段 —— 兜底给"没有配 X-Real-IP 的代理"；</li>
     *   <li>{@code getRemoteAddr()} —— 开发态直连 8080 时走这条路。</li>
     * </ol>
     *
     * <p>⚠️ <b>本函数的返回值"可不可信"，完全取决于下面三条信任前提（T80/P3）</b>。
     * 这三条里任何一条被破坏，{@code X-Real-IP} / {@code X-Forwarded-For}
     * 就退化成"客户端自己写的字符串"—— 注册频控（T79/F6）也就随之形同虚设：
     * 攻击者只要每次换一个头，就能无限注册。
     *
     * <ol>
     *   <li><b>nginx（8088）是公网唯一入口</b>：所有外部请求都经过它，
     *       由它用 {@code proxy_set_header X-Real-IP $remote_addr} <b>无条件覆盖</b>
     *       客户端传来的同名头。少了这一层，客户端想写什么就写什么；</li>
     *   <li><b>gateway 的 {@code server.address: 127.0.0.1}（T51/T56）不许改回 {@code 0.0.0.0}</b>：
     *       一旦业务端口绑到全网卡，第 1 条就被绕开了 —— 请求可以<b>不打 nginx</b>
     *       直连 8080，此时没有任何代理替我们重写这个头；
     *       （T80/P0-1 实测：8080-8085 六个业务端口<b>仍然全部</b>是 {@code 127.0.0.1}）；</li>
     *   <li><b>没有其他进程另外开端口对外（T80/P0-1）</b>：此前 devtools 的 LiveReload
     *       在 {@code 0.0.0.0:35729} 上另开了一个口子，它不在 T51 的收敛范围内。
     *       换成 jar 启动 + 两个 {@code -Dspring.devtools.*=false} 之后这个口子已消失；
     *       如果哪天又把 {@code spring-boot-devtools} 用 {@code spring-boot:run} 跑起来，
     *       请重新确认 35729 没有回到监听状态。</li>
     * </ol>
     *
     * <p><b>怎么自查</b>：{@code netstat -ano | findstr LISTENING}，应当看到
     * 8080-8085 全是 {@code 127.0.0.1}、没有 {@code 0.0.0.0:35729}；
     * 公网只有 8088 在 {@code 0.0.0.0}。
     */
    private String clientIp(HttpServletRequest request) {
        String xRealIp = request.getHeader("X-Real-IP");
        if (xRealIp != null && !xRealIp.isBlank() && !"unknown".equalsIgnoreCase(xRealIp)) {
            return xRealIp.trim();
        }

        String xForwardedFor = request.getHeader("X-Forwarded-For");
        if (xForwardedFor != null && !xForwardedFor.isBlank() && !"unknown".equalsIgnoreCase(xForwardedFor)) {
            // XFF 形如 "client, proxy1, proxy2"，最左是原始客户端
            int comma = xForwardedFor.indexOf(',');
            String first = comma > 0 ? xForwardedFor.substring(0, comma) : xForwardedFor;
            if (!first.isBlank()) {
                return first.trim();
            }
        }

        String remote = request.getRemoteAddr();
        return remote == null ? "unknown" : remote;
    }

    @GetMapping("/info")
    public Result<UserInfoResponse> getUserInfo(HttpServletRequest request) {
        String token = request.getHeader(JwtUtils.HEADER_NAME);
        if (token != null && token.startsWith(JwtUtils.TOKEN_PREFIX)) {
            token = token.substring(JwtUtils.TOKEN_PREFIX.length());
        }

        Long userId = JwtUtils.getUserId(token);
        UserInfoResponse userInfo = userService.getUserInfo(userId);
        return Result.success(userInfo);
    }

    @GetMapping("/list")
    public Result<List<UserInfoResponse>> listAllUsers() {
        return Result.success(userService.listAllUsers());
    }

    // ==================== 个人中心 ====================
    // 下面 5 个接口是 Profile.vue 一直在调、但后端此前完全不存在的。
    // 一律以 JWT 里的 userId 为准，不接受前端传 userId —— 否则任何人都能改别人的资料。

    /** 第三方登录绑定状态（Profile.vue 用它决定是否显示账号安全设置）。 */
    @GetMapping("/oauth-status")
    public Result<OauthStatusResponse> oauthStatus(HttpServletRequest request) {
        return Result.success(userService.getOauthStatus(currentUserId(request)));
    }

    @PutMapping("/email")
    public Result<UserInfoResponse> updateEmail(@RequestBody UpdateEmailRequest body,
                                                HttpServletRequest request) {
        return Result.success(userService.updateEmail(currentUserId(request), body.getEmail()));
    }

    @PutMapping("/username")
    public Result<UserInfoResponse> updateUsername(@RequestBody UpdateUsernameRequest body,
                                                   HttpServletRequest request) {
        return Result.success(userService.updateUsername(currentUserId(request), body.getUsername()));
    }

    /**
     * 校验当前密码。
     *
     * <p>返回 {@code {"valid": true/false}} 而不是裸的 boolean：前端读的是
     * {@code res.data?.valid}，裸 boolean 会让 data 变成 true，取属性得到 undefined，
     * 页面会一直提示"密码错误"。
     *
     * <p>密码错本身是正常业务结果，返回 200 + valid=false，不走异常通道，
     * 否则浏览器控制台会红一片。
     */
    @PostMapping("/verify-password")
    public Result<Map<String, Boolean>> verifyPassword(@RequestBody VerifyPasswordRequest body,
                                                       HttpServletRequest request) {
        boolean valid = userService.verifyPassword(currentUserId(request), body.getPassword());
        Map<String, Boolean> result = new HashMap<>();
        result.put("valid", valid);
        return Result.success(result);
    }

    @PostMapping("/changepwd")
    public Result<Void> changePassword(@RequestBody ChangePasswordRequest body,
                                       HttpServletRequest request) {
        userService.changePassword(currentUserId(request), body.getOldPassword(), body.getNewPassword());
        return Result.success();
    }

    /**
     * 从 Authorization 头解析当前登录用户 ID。
     *
     * <p>解析不出（没带 token / token 过期）时抛 401，而不是让 userId 变成 null
     * 往下走——那样会在 SQL 里查出"用户不存在"，把"没登录"误报成"用户不存在"。
     */
    private Long currentUserId(HttpServletRequest request) {
        String token = request.getHeader(JwtUtils.HEADER_NAME);
        if (token != null && token.startsWith(JwtUtils.TOKEN_PREFIX)) {
            token = token.substring(JwtUtils.TOKEN_PREFIX.length());
        }
        Long userId = JwtUtils.getUserId(token);
        if (userId == null) {
            throw new RuntimeException(ResultCode.UNAUTHORIZED.getMessage());
        }
        return userId;
    }

    // ==================== 管理端 ====================

    /** 拉黑 / 取消拉黑。status：0=禁用, 1=正常 */
    @AuditAction(action = "USER_STATUS_UPDATE", level = "D", target = "USER", targetIdParam = "userId")
    @PutMapping("/{userId}/blacklist")
    public Result<Void> updateBlacklist(@PathVariable Long userId,
                                        @RequestBody UserStatusRequest request) {
        userService.updateStatus(userId, request.getStatus());
        return Result.success();
    }

    @DeleteMapping("/{userId}")
    public Result<Void> deleteUser(@PathVariable Long userId) {
        userService.deleteUser(userId);
        return Result.success();
    }

    @PostMapping("/oauth/gitee")
    public Result<Map<String, String>> giteeCallback(@RequestBody Map<String, String> params) {
        String code = params.get("code");
        String token = giteeOAuthService.loginByGitee(code);
        Map<String, String> result = new HashMap<>();
        result.put("token", token);
        return Result.success(result);
    }
}
