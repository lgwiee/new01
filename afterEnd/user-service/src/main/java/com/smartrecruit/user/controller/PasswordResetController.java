package com.smartrecruit.user.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.user.service.impl.PasswordResetCodeService;
import com.smartrecruit.user.service.impl.PasswordResetService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 找回密码的两条通道（T174 之后并存）。
 *
 * <h3>为什么是两组端点而不是把旧端点改掉</h3>
 * <ol>
 *   <li><b>老链接仍在邮件里飞</b>：用户邮箱里可能存着昨天发的链接，改掉 {@code /reset/confirm}
 *       就会让那些链接全部失效 —— 这不是"升级"，是把已经承诺过的东西弄坏。</li>
 *   <li><b>两条通道的凭据形态不同</b>：链接通道是"库里一行 token"（1 小时），
 *       验证码通道是"Redis 里一张 10 分钟的一次性票"。硬揉进一个端点，
 *       会让 {@code token} 这个字段同时表示两种东西，前端和日志都会歧义。</li>
 * </ol>
 * 分组方式：{@code /send|verify|confirm} = 链接通道；{@code /code|verify-code|confirm-by-code} = 验证码通道。
 *
 * <h3>HTTP 状态由谁决定</h3>
 * 本类只 return {@code Result}，状态码统一由 {@code ResultStatusAdvice} 按 body.code 翻译
 * （T170/T171 的既有机制）：
 * <ul>
 *   <li>发码成功 → 200（<b>邮箱不存在也是 200</b>，防枚举，见 service 注释）；</li>
 *   <li>发信失败 → service 抛 {@code BusinessException(503)} → 真 HTTP 503；</li>
 *   <li>码错/过期/超次、票失效/已用 → 400。</li>
 * </ul>
 * 所以这里<b>不</b>用 {@code ResponseEntity}、也不写 {@code @ResponseStatus} —— 一处口径。
 */
@Slf4j
@RestController
@RequestMapping("/api/user/reset")
@RequiredArgsConstructor
public class PasswordResetController {

    private final PasswordResetService passwordResetService;
    private final PasswordResetCodeService passwordResetCodeService;

    // ── 链接通道（T173 起就在，T174 一行没动，只是把"为什么留"写在这里）──────────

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
            // ── T203：失效 token 是**客户端问题**，不该回 500 ─────────────────────
            // 改前这里是 Result.error("链接已过期或无效")，而 Result.error(String) 用的是
            // ResultCode.ERROR 的默认码 500 —— 于是 ResultStatusAdvice 把 body.code=500
            // 翻成真 HTTP 500。后果不是"多一个数字"，而是 curl / 网关监控 / 日志告警
            // 一致地把"用户点了一个过期链接"记成"用户服务故障"（实测改前 500 / 20ms）。
            // 只换码、不动文案：这句话前端会原样展示，逐字保持。
            return Result.error(ResultCode.BAD_REQUEST.getCode(), "链接已过期或无效");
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

    // ── 验证码通道（T174）────────────────────────────────────────────────────────

    /**
     * 发码。响应文案<b>恒定</b>为「若该邮箱已注册，验证码已发送」：
     * 邮箱不存在、格式错、60 秒内重复请求都走这一句，调用方无法据此判断邮箱是否存在。
     */
    @PostMapping("/code")
    public Result<Void> sendResetCode(@RequestBody Map<String, String> request) {
        String email = request.get("email");
        passwordResetCodeService.sendCode(email);
        return Result.success(PasswordResetCodeService.MSG_SENT, null);
    }

    /**
     * 校验码并换票。
     *
     * <p>成功返回 {@code {"resetTicket": "32位"}}。前端拿到后跳到
     * {@code /reset-password?ticket=xxx}；<b>票不放在 URL 之外的地方</b>（比如 localStorage），
     * 是为了刷新页面还能继续、且关掉标签页就自然消失。
     */
    @PostMapping("/verify-code")
    public Result<Map<String, String>> verifyResetCode(@RequestBody Map<String, String> request) {
        String ticket = passwordResetCodeService.verifyCode(request.get("email"), request.get("code"));
        return Result.success(Map.of("resetTicket", ticket));
    }

    /**
     * 用票改密码。票一次性：同一个票第二次进来会拿到 400「验证链接已失效」。
     */
    @PostMapping("/confirm-by-code")
    public Result<Void> confirmResetByCode(@RequestBody Map<String, String> request) {
        String ticket = request.get("resetTicket");
        String password = request.get("password");
        passwordResetCodeService.resetPasswordByTicket(ticket, password);
        return Result.success("密码重置成功，请重新登录", null);
    }
}
