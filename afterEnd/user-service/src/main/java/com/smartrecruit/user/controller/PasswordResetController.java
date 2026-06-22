package com.smartrecruit.user.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.user.service.impl.PasswordResetService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/user/reset")
@RequiredArgsConstructor
public class PasswordResetController {

    private final PasswordResetService passwordResetService;

    @PostMapping("/send")
    public Result<Void> sendResetLink(@RequestBody Map<String, String> request) {
        String email = request.get("email");
        passwordResetService.sendResetLink(email);
        return Result.success("若该邮箱已注册，重置链接已发送至您的邮箱", null);
    }

    @GetMapping("/verify")
    public Result<Boolean> verifyToken(@RequestParam String token) {
        boolean valid = passwordResetService.verifyToken(token);
        if (!valid) {
            return Result.error("链接已过期或无效");
        }
        return Result.success(true);
    }

    @PostMapping("/confirm")
    public Result<Void> confirmReset(@RequestBody Map<String, String> request) {
        String token = request.get("token");
        String password = request.get("password");
        passwordResetService.resetPassword(token, password);
        return Result.success("密码重置成功，请重新登录", null);
    }
}
