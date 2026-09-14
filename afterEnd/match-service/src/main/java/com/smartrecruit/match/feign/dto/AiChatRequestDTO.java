package com.smartrecruit.match.feign.dto;

import lombok.Data;

/**
 * 调 user-service 内部接口 {@code POST /internal/ai/chat} 的请求体。
 *
 * <p>刻意不传 Key、不传用户 ID：Key 由 user-service 自己解析，
 * 用户 ID 由透传的 Authorization 头解析（见 {@code InternalAiController}）。
 */
@Data
public class AiChatRequestDTO {

    private String systemPrompt;

    private String userPrompt;

    private Integer maxTokens;
}
