package com.smartrecruit.user.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.user.dto.AiChatRequest;
import com.smartrecruit.user.dto.AiChatResponse;
import com.smartrecruit.user.service.ai.UserAiConfigService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * <b>服务内部</b> AI 转发接口（T16/P2），只给 match-service 的
 * {@code POST /api/match/explain} 调用。
 *
 * <h3>为什么要有这个接口，而不是让 match-service 直连 DeepSeek</h3>
 * 需求书 5.3 的口径是"match-service 先问 user-service 有没有自己的 Key"。
 * 如果问完把明文 Key 交给 match-service 去调，Key 就得跨服务传一次——
 * 那它必然出现在某次服务间响应里，而验收第 ⑥ 条要求
 * "所有接口响应与日志里都不出现完整 Key"。
 * 于是这里把"调用"这一步也留在 user-service：密文、解密密钥、免费额度计数都只有一份，
 * match-service 只递提示词、拿文案。
 *
 * <h3>暴露面</h3>
 * 路径故意放在 {@code /internal/**}，<b>不在网关的路由表里</b>
 * （网关只转发 /api/user|resume|job|match|admin），所以外部经 8080 打不到它。
 * 它仍然监听在 8081 上，属于"内网可信"假设——生产环境应再加一道服务间鉴权或网络策略。
 *
 * <h3>身份</h3>
 * 复用调用方透传过来的 Authorization 头解析 userId，
 * 不接受请求体里的 userId（否则可以冒用别人的 Key 和免费额度）。
 */
@Slf4j
@RestController
@RequestMapping("/internal/ai")
@RequiredArgsConstructor
public class InternalAiController {

    private final UserAiConfigService userAiConfigService;

    @PostMapping("/chat")
    public Result<AiChatResponse> chat(@RequestBody AiChatRequest body, HttpServletRequest request) {
        Long userId = currentUserId(request);
        if (userId == null) {
            // 身份解析不出来就直接拒，不要让空 userId 往下走成"用户不存在"。
            return Result.error(ResultCode.UNAUTHORIZED.getCode(),
                    "内部调用缺少有效身份：请携带 Authorization 头");
        }
        return Result.success(userAiConfigService.chat(userId, body));
    }

    private Long currentUserId(HttpServletRequest request) {
        String token = request.getHeader(JwtUtils.HEADER_NAME);
        if (token != null && token.startsWith(JwtUtils.TOKEN_PREFIX)) {
            token = token.substring(JwtUtils.TOKEN_PREFIX.length());
        }
        return JwtUtils.getUserId(token);
    }
}
