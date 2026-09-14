package com.smartrecruit.user.controller;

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
    public Result<Map<String, String>> register(@RequestBody RegisterRequest request) {
        String token = userService.register(request);
        Map<String, String> result = new HashMap<>();
        result.put("token", token);
        return Result.success(result);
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
