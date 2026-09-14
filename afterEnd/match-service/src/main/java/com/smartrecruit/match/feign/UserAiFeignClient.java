package com.smartrecruit.match.feign;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.match.feign.dto.AiChatRequestDTO;
import com.smartrecruit.match.feign.dto.AiChatResponseDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/**
 * 调 user-service 的 <b>服务内部</b> AI 转发接口（T16/P2）。
 *
 * <p>路径是 {@code /internal/ai/chat}，不是 {@code /api/user/...}：
 * 网关只转发 {@code /api/**}，所以它不会被外部打到。
 *
 * <p>{@code Authorization} 头由 {@code MatchServiceImpl} 原样透传过来，
 * user-service 用它解析 userId —— 于是"谁消耗谁的额度"由 token 决定，
 * 请求体里塞别人的 userId 也没用。
 */
@FeignClient(name = "user-service", contextId = "userAiFeignClient")
public interface UserAiFeignClient {

    @PostMapping("/internal/ai/chat")
    Result<AiChatResponseDTO> chat(@RequestHeader(value = "Authorization", required = false) String authorization,
                                   @RequestBody AiChatRequestDTO request);
}
