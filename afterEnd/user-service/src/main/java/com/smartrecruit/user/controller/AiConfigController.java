package com.smartrecruit.user.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.user.dto.*;
import com.smartrecruit.user.service.ai.UserAiConfigService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

/**
 * 每用户自带 DeepSeek API Key 的配置接口（T16/P2，需求书 5.2）。
 *
 * <p>四个接口全在 {@code /api/user/ai-config} 下，经网关 8080 的 {@code /api/user/**} 路由可达。
 *
 * <p><b>一律以 JWT 里的 userId 为准</b>，不接受前端传 userId ——
 * 否则任何人都能改别人的 AI 配置、消耗别人的免费额度。
 *
 * <p><b>响应里永远只有脱敏 Key</b>（{@code sk-****abcd}），这是验收第 ⑥ 条。
 */
@Slf4j
@RestController
@RequestMapping("/api/user/ai-config")
@RequiredArgsConstructor
public class AiConfigController {

    private final UserAiConfigService userAiConfigService;

    /** 查询当前用户的 AI 配置（含脱敏 Key、免费额度状态）。 */
    @GetMapping
    public Result<AiConfigResponse> getConfig(HttpServletRequest request) {
        return Result.success(userAiConfigService.getConfig(currentUserId(request)));
    }

    /**
     * 保存 AI 配置。
     *
     * <p>apiKey 语义：空字符串=保持不变，{@code null}/{@code __CLEAR__}=清除，其它=覆盖。
     */
    @PutMapping
    public Result<AiConfigResponse> saveConfig(@RequestBody AiConfigUpdateRequest body,
                                               HttpServletRequest request) {
        return Result.success(userAiConfigService.saveConfig(currentUserId(request), body));
    }

    /**
     * 测试连通性。
     *
     * <p>失败时把上游结果如实回显（401 Key 无效 / 402 余额不足 / 429 限流），
     * 同时<b>依然返回 HTTP 200 + 业务 code 200</b>：
     * "Key 填错了"是正常业务结果，不是服务端故障，
     * 用 5xx 表达会让浏览器控制台红一片、前端还得额外区分网络错误与业务错误。
     */
    @PostMapping("/test")
    public Result<AiConfigTestResponse> testConnection(@RequestBody(required = false) AiConfigTestRequest body,
                                                       HttpServletRequest request) {
        return Result.success(userAiConfigService.testConnection(currentUserId(request), body));
    }

    /** 额度状态，前端据此决定要不要弹"请填写 API Key"。 */
    @GetMapping("/quota")
    public Result<AiQuotaResponse> getQuota(HttpServletRequest request) {
        return Result.success(userAiConfigService.getQuota(currentUserId(request)));
    }

    /**
     * 从 Authorization 头解析当前登录用户 ID。
     *
     * <p>与 {@link UserController#currentUserId} 同一套规则：解析不出就抛 401，
     * 不让 userId 变成 null 继续往下走（那会把"没登录"误报成"用户不存在"）。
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
}
