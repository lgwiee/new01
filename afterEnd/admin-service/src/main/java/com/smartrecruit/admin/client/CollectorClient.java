package com.smartrecruit.admin.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Python 采集端（boss-agent-cli 的 FastAPI 封装）的调用入口。
 *
 * <p>管理端不像 job-service 那样一次把 pages 全丢给采集端抓完，而是**一页一次调用**。
 * 这样"停止任务"能在页与页之间真正生效——一次性抓完的写法中途掐不断，
 * 只能等它跑完再把状态改成已停止，那是个假停止。
 *
 * <p>中文参数编码沿用 job-service 踩过坑后确定的写法：
 * 自己 encode 一次得到纯 ASCII 串，再交给 URI.create()。
 * 直接把带中文的字符串塞给 RestClient 会被框架二次编码，
 * 变成 %25E9%95%BF... 这种双重编码，采集端会报"未知城市"。
 */
@Slf4j
@Component
public class CollectorClient {

    private static final String SEARCH_PATH = "/api/jobs/search";
    private static final int PAGE_SIZE = 15;

    private final RestClient restClient;
    private final String baseUrl;

    public CollectorClient(@Value("${collector.base-url}") String baseUrl,
                           @Value("${collector.timeout-seconds:180}") int timeoutSeconds) {
        this.baseUrl = baseUrl;

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));

        this.restClient = RestClient.builder()
                .requestFactory(factory)
                .build();
    }

    /**
     * 抓取指定页。
     *
     * @param platform 采集平台：zhipin（BOSS 直聘）/ zhilian（智联招聘）/ liepin（猎聘）。
     *                透传给采集端的 {@code /api/jobs/search?platform=...}，由采集端决定走哪个渠道。
     * @return 采集端返回的 data 数组里每一条职位（原始 map，不做结构假设）
     */
    public List<Map<String, Object>> searchOnePage(String query, String city, int page, String platform) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(baseUrl + SEARCH_PATH)
                .queryParam("query", query)
                .queryParam("page", page)
                .queryParam("pages", 1)
                .queryParam("count", PAGE_SIZE);
        if (city != null && !city.isBlank()) {
            builder.queryParam("city", city);
        }
        if (platform != null && !platform.isBlank()) {
            builder.queryParam("platform", platform);
        }

        // encode() 之后一定是纯 ASCII，URI.create 不会二次编码
        URI uri = URI.create(builder.encode(StandardCharsets.UTF_8).toUriString());
        log.info("调用采集端: {}", uri);

        Map<String, Object> response;
        try {
            response = restClient.get()
                    .uri(uri)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {});
        } catch (RestClientResponseException e) {
            throw new RuntimeException(describeCollectorError(e), e);
        }

        if (response == null) {
            throw new RuntimeException("采集端返回空响应");
        }
        if (!Boolean.TRUE.equals(response.get("ok"))) {
            Object error = response.get("error");
            throw new RuntimeException("采集端返回失败：" + (error == null ? "未知错误" : error));
        }

        Object data = response.get("data");
        if (!(data instanceof List<?> list)) {
            return Collections.emptyList();
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) list;
        return items;
    }

    /**
     * 把采集端的错误翻译成人能看懂、且能指导下一步动作的话。
     *
     * <p>409 是采集端识别出账号风控后专门返回的，必须让人一眼知道"停手"，
     * 否则很容易在风控状态下继续重试，把账号问题拖得更严重。
     */
    private String describeCollectorError(RestClientResponseException e) {
        int code = e.getStatusCode().value();
        String body = abbreviate(e.getResponseBodyAsString(), 200);
        return switch (code) {
            case 409 -> "采集被平台风控拦截（ACCOUNT_RISK）。请立即停止采集，"
                    + "用普通浏览器打开 zhipin.com 手动完成验证后再试";
            case 401 -> "采集端登录态已失效，请执行 boss login --cookie-source edge 免扫码重新登录";
            case 400 -> "采集参数不合法：" + body;
            default -> "采集端返回 HTTP " + code + "：" + body;
        };
    }

    private String abbreviate(String text, int maxLength) {
        if (text == null || text.isBlank()) {
            return "(响应体为空)";
        }
        String trimmed = text.trim();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength) + "...";
    }
}
