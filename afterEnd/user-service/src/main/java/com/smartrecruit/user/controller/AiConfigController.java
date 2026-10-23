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

    // ======================================================================
    // T98：多 Provider（DeepSeek / 智谱 / ChatGPT）
    // ----------------------------------------------------------------------
    // 四个新接口都挂在 /api/user/ai-config 下，和旧接口是"并列"而不是"替换"：
    // 旧的 GET / PUT / POST /test 全部保持原语义可用（任务 2 的硬要求）。
    // 每个写接口都返回**整份配置**（而不是只回"成功"），前端拿到就能一次性刷新
    // 三张卡 + 顶部状态区，省掉一次额外 GET、也避免中途状态不一致。
    // ======================================================================

    /**
     * 保存指定通道（不存在则新建）。
     *
     * <p>apiKey 三态与旧接口一致（T100）：<b>缺字段/null/空串=不改</b>，
     * 只有 {@code __CLEAR__}=清除，其它=覆盖。
     * <b>本接口不切换默认通道</b>——切换是 {@link #setDefaultProvider} 的事。
     * 只有"该用户还没有任何通道"时，第一条会自动成为默认（否则谁都不是默认，用户会以为没生效）。
     */
    @PutMapping("/provider")
    public Result<AiConfigResponse> saveProvider(@RequestBody AiProviderSaveRequest body,
                                                 HttpServletRequest request) {
        Long userId = currentUserId(request);
        userAiConfigService.saveProvider(userId, body);
        return Result.success(userAiConfigService.getConfig(userId));
    }

    /**
     * 测试指定通道的连通性。
     *
     * <p>与旧 {@code POST /test} 的区别：由前端指名测哪一家，且顺带返回该通道保存的
     * baseUrl/model 覆盖后的真实结果。失败仍然 <b>HTTP 200 + code 200</b>，
     * 把 401/402/429 如实放进 {@code data.message}（沿用既有口径）。
     */
    @PostMapping("/provider/test")
    public Result<AiConfigTestResponse> testProvider(@RequestBody(required = false) AiProviderTestRequest body,
                                                     HttpServletRequest request) {
        return Result.success(userAiConfigService.testProvider(currentUserId(request), body));
    }

    /**
     * 清除某通道的 Key：<b>保留行</b>（hasKey 变 false），baseUrl/model 与默认标记都不动。
     *
     * <p>为什么不是删行：删了之后前端那张卡会掉回"预设值"，用户辛苦调过的
     * 模型名/自定义地址一起消失；而"我只想换个 Key"是最常见的操作。
     */
    @DeleteMapping("/provider/{provider}")
    public Result<AiConfigResponse> clearProviderKey(@PathVariable("provider") String provider,
                                                     HttpServletRequest request) {
        Long userId = currentUserId(request);
        userAiConfigService.clearProviderKey(userId, provider);
        return Result.success(userAiConfigService.getConfig(userId));
    }

    /** 切换默认通道（同一事务内先清零再置一，任何时刻最多一个默认）。 */
    @PutMapping("/default/{provider}")
    public Result<AiConfigResponse> setDefaultProvider(@PathVariable("provider") String provider,
                                                       HttpServletRequest request) {
        Long userId = currentUserId(request);
        userAiConfigService.setDefaultProvider(userId, provider);
        return Result.success(userAiConfigService.getConfig(userId));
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
