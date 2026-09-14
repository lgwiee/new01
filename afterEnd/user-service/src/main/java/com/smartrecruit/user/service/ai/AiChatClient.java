package com.smartrecruit.user.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 调用 DeepSeek（OpenAI 兼容的 {@code /v1/chat/completions}）。
 *
 * <p>与 resume-service 的 {@code DeepSeekClient} 是同一套协议，但<b>本类不读取任何配置里的 Key</b>：
 * Key 由调用方按"用户自带 / 平台免费额度"两条通道解析后传进来，
 * 于是同一段代码就能支撑两种凭证来源。
 *
 * <p><b>日志红线</b>：本类不打请求体、不打请求头（Authorization 在里面），
 * 只打状态码与裁剪过的上游错误摘要。
 */
@Slf4j
@Component
public class AiChatClient {

    /** 上游错误摘要的最大长度：够定位问题，又不会把整页响应灌进日志。 */
    private static final int ERROR_SNIPPET_LIMIT = 200;

    private final ObjectMapper objectMapper;

    public AiChatClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 发一次对话请求并要求拿到非空文案。
     *
     * <p>本方法<b>只返回结果、不抛异常</b>：AI 上游不可用属于"可预期的降级场景"，
     * 让它以业务结果的形式回到调用方，才不会穿透成 500 白屏（需求书 5.3 第 5 条）。
     */
    public AiCallResult chat(String baseUrl, String apiKey, String model,
                             String systemPrompt, String userPrompt,
                             int maxTokens, int timeoutSec) {
        AiCallResult raw = post(baseUrl, apiKey, model, systemPrompt, userPrompt, maxTokens, timeoutSec);
        if (!raw.ok()) {
            return raw;
        }
        if (raw.content() == null || raw.content().isBlank()) {
            log.warn("AI 上游返回 200，但 choices[0].message.content 为空");
            return AiCallResult.fail(200, "AI 返回内容为空");
        }
        return raw;
    }

    /**
     * 连通性探针：只要求上游返回 2xx，<b>不要求有内容</b>。
     *
     * <p>{@code /ai-config/test} 用它。之所以和 {@link #chat} 分开：
     * 探针只发 {@code max_tokens=1} 这种极小的请求，模型很可能返回空串，
     * 若沿用 chat 的"必须有内容"判定，会把一条正常的 Key 误报成失败。
     */
    public AiCallResult ping(String baseUrl, String apiKey, String model, int timeoutSec) {
        return post(baseUrl, apiKey, model, "You are a connectivity probe.", "ping", 1, timeoutSec);
    }

    private AiCallResult post(String baseUrl, String apiKey, String model,
                              String systemPrompt, String userPrompt,
                              int maxTokens, int timeoutSec) {

        if (apiKey == null || apiKey.isBlank()) {
            return AiCallResult.fail(0, "缺少可用的 API Key");
        }
        String normalizedBaseUrl = normalizeBaseUrl(baseUrl);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", 0);
        body.put("stream", false);
        body.put("max_tokens", Math.max(1, maxTokens));
        body.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt == null ? "" : systemPrompt),
                Map.of("role", "user", "content", userPrompt == null ? "" : userPrompt)
        ));

        RestClient restClient = RestClient.builder()
                .baseUrl(normalizedBaseUrl)
                .requestFactory(requestFactory(timeoutSec))
                .build();

        try {
            String raw = restClient.post()
                    .uri(chatPath(normalizedBaseUrl))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            return AiCallResult.ok(200, extractContent(raw));
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            String snippet = snippet(e.getResponseBodyAsString());
            log.warn("调用 AI 上游失败：HTTP {}（{}）", status, snippet);
            return AiCallResult.fail(status, describeStatus(status, snippet));
        } catch (Exception e) {
            // 网络不通 / 超时 / DNS 失败都走这里。状态码给 0，表示"请求没拿到响应"。
            String msg = e.getClass().getSimpleName() + "：" + e.getMessage();
            log.warn("调用 AI 上游异常（未拿到 HTTP 响应）：{}", msg);
            return AiCallResult.fail(0, "无法连接 AI 服务：" + msg);
        }
    }

    /** 从 OpenAI 兼容响应里取 {@code choices[0].message.content}，取不到返回 null。 */
    private String extractContent(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(raw);
            JsonNode choices = root.path("choices");
            if (choices.isArray() && !choices.isEmpty()) {
                return choices.get(0).path("message").path("content").asText(null);
            }
            return null;
        } catch (Exception e) {
            log.warn("AI 响应不是合法 JSON，无法取 content");
            return null;
        }
    }

    /**
     * 把上游 HTTP 状态翻译成人话。
     * 需求书 5.2 要求"失败要把上游错误如实回显"——这里的 401/402/429 就是如实回显。
     */
    private static String describeStatus(int status, String snippet) {
        String suffix = snippet == null || snippet.isBlank() ? "" : "（上游返回：" + snippet + "）";
        return switch (status) {
            case 400 -> "400 请求参数错误：模型名或请求格式不被上游接受" + suffix;
            case 401 -> "401 Key 无效：API Key 不正确或已被撤销" + suffix;
            case 402 -> "402 余额不足：该 Key 所属账户余额不足" + suffix;
            case 403 -> "403 无权访问：该 Key 没有调用该模型的权限" + suffix;
            case 404 -> "404 接口不存在：请检查 Base URL 是否正确" + suffix;
            case 429 -> "429 请求过于频繁（限流）：请稍后再试" + suffix;
            default -> {
                if (status >= 500) {
                    yield "上游服务异常（HTTP " + status + "）：请稍后重试" + suffix;
                }
                yield "调用失败（HTTP " + status + "）" + suffix;
            }
        };
    }

    private static String snippet(String body) {
        if (body == null) {
            return null;
        }
        String s = body.replaceAll("\\s+", " ").trim();
        return s.length() <= ERROR_SNIPPET_LIMIT ? s : s.substring(0, ERROR_SNIPPET_LIMIT) + "…";
    }

    private static String normalizeBaseUrl(String baseUrl) {
        String url = (baseUrl == null || baseUrl.isBlank()) ? "https://api.deepseek.com" : baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    /** 用户可能把 Base URL 填成 {@code .../v1}，也可能只填域名，两种都兼容。 */
    private static String chatPath(String normalizedBaseUrl) {
        return normalizedBaseUrl.endsWith("/v1") ? "/chat/completions" : "/v1/chat/completions";
    }

    private static SimpleClientHttpRequestFactory requestFactory(int timeoutSec) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(Math.max(5, timeoutSec)));
        return factory;
    }
}
