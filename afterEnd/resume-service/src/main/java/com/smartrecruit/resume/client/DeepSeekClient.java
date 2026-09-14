package com.smartrecruit.resume.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.resume.dto.AiResumeParseResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 调用 DeepSeek（OpenAI 兼容的 /v1/chat/completions）解析简历。
 *
 * <p>写成 OpenAI 兼容格式是为了将来能无痛切到通义千问、智谱等：
 * 只需改 application.yaml 里的 base-url / model / api-key。
 */
@Slf4j
@Component
public class DeepSeekClient {

    private static final String CHAT_PATH = "/v1/chat/completions";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    @Value("${ai.api.model}")
    private String model;

    public DeepSeekClient(ObjectMapper objectMapper,
                          @Value("${ai.api.base-url}") String baseUrl,
                          @Value("${ai.api.timeout-seconds:120}") int timeoutSeconds) {
        this.objectMapper = objectMapper;
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(clientHttpRequestFactory(timeoutSeconds))
                .build();
    }

    private static org.springframework.http.client.ClientHttpRequestFactory clientHttpRequestFactory(int timeoutSeconds) {
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        // 简历解析是长请求，模型可能要几十秒才返回
        factory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        return factory;
    }

    /**
     * 用给定提示词解析简历正文，返回结构化结果。
     */
    public AiResumeParseResult parse(String systemPrompt, String resumeText, String apiKey) {
        Map<String, Object> body = Map.of(
                "model", model,
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", resumeText)
                ),
                "temperature", 0,
                "stream", false
        );

        String raw = restClient.post()
                .uri(CHAT_PATH)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class);

        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("AI 返回为空");
        }
        return extractResult(raw);
    }

    /**
     * 从 AI 响应里取出 content 并反序列化。
     * 模型偶尔会用 ```json 代码块包裹，这里做容错剥离。
     */
    private AiResumeParseResult extractResult(String raw) {
        JsonNodeHolder holder = readHolder(raw);
        String content = holder.content();
        if (content == null || content.isBlank()) {
            throw new IllegalStateException("AI 响应缺少 choices[0].message.content: " + raw);
        }

        String json = stripCodeFence(content);
        try {
            return objectMapper.readValue(json, AiResumeParseResult.class);
        } catch (Exception e) {
            log.error("AI 返回内容不是合法 JSON: {}", json, e);
            throw new IllegalStateException("AI 返回内容无法解析为结构化 JSON", e);
        }
    }

    private record JsonNodeHolder(String content) {
    }

    private JsonNodeHolder readHolder(String raw) {
        try {
            var root = objectMapper.readTree(raw);
            var choices = root.path("choices");
            if (choices.isArray() && !choices.isEmpty()) {
                return new JsonNodeHolder(choices.get(0).path("message").path("content").asText(null));
            }
            return new JsonNodeHolder(null);
        } catch (Exception e) {
            throw new IllegalStateException("AI 响应解析失败: " + raw, e);
        }
    }

    private String stripCodeFence(String content) {
        String s = content.trim();
        if (s.startsWith("```")) {
            int firstNewline = s.indexOf('\n');
            int lastFence = s.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return s.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return s;
    }
}
