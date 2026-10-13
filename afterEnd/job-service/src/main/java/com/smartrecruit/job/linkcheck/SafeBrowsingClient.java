package com.smartrecruit.job.linkcheck;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * <b>可选路径</b>：Google Safe Browsing（T76 §B3）。<b>默认关闭。</b>
 *
 * <p><b>为什么它默认关，而且不是"顺手打开更强"</b>：三个理由，每一个单独都足以让它默认关 ——
 * <ol>
 *   <li><b>它会把用户待检查的 URL 发给 Google</b>。本单的硬要求是"绝不把用户 URL
 *       外发给任何第三方"。一个默认打开的 Safe Browsing 会当场推翻这条口径，
 *       所以它必须是<b>用户显式开启</b>的增强项；</li>
 *   <li><b>有合规限制</b>：T74 §4.4 核实 —— 仅限非商业用途、必须署名 Google、返回措辞是
 *       "疑似"；用在毕设演示属于非商业，但这条边界必须在报告里写清；</li>
 *   <li><b>要 key</b>，而"不要让我操作，除了注册"意味着这一条本来就是留给用户自己去注册的。</li>
 * </ol>
 *
 * <p>所以本类的作用是：<b>把代码路径和配置位留好，等用户注册完填 key 就能用</b>。
 * 未配置时 {@link #check(String)} 返回 {@code not_configured}，绝不抛异常、
 * 绝不影响本地黑名单的判定结果。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SafeBrowsingClient {

    private static final String CLIENT_ID = "smart-recruit";
    private static final String CLIENT_VERSION = "1.0";

    private final LinkCheckProperties properties;
    private final ObjectMapper objectMapper;

    private volatile RestClient http;

    /** 无论配置如何都不抛异常。 */
    public LinkCheckResponse.SafeBrowsingInfo check(String url) {
        LinkCheckResponse.SafeBrowsingInfo info = new LinkCheckResponse.SafeBrowsingInfo();
        LinkCheckProperties.SafeBrowsing cfg = properties.getSafeBrowsing();
        info.setEnabled(cfg.isEnabled());

        if (!cfg.usable()) {
            info.setInvoked(false);
            info.setVerdict("not_configured");
            info.setNote(cfg.isEnabled()
                    ? "已启用但未填写 api-key，本次未调用。"
                    : "默认关闭（会把待检查的 URL 发送给 Google，与\"不外发用户 URL\"的口径冲突）。"
                      + "如需开启：注册拿到 key 后，把 smart-recruit.link-check.safe-browsing.enabled 置 true 并填入 api-key。");
            return info;
        }

        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("client", Map.of("clientId", CLIENT_ID, "clientVersion", CLIENT_VERSION));
            body.put("threatInfo", Map.of(
                    "threatTypes", List.of("MALWARE", "SOCIAL_ENGINEERING", "UNWANTED_SOFTWARE",
                            "POTENTIALLY_HARMFUL_APPLICATION"),
                    "platformTypes", List.of("ANY_PLATFORM"),
                    "threatEntryTypes", List.of("URL"),
                    "threatEntries", List.of(Map.of("url", url))));

            String json = objectMapper.writeValueAsString(body);
            String fullUrl = cfg.getEndpoint() + "?key=" + URLEncoder.encode(cfg.getApiKey(), StandardCharsets.UTF_8);

            String resp = client().post()
                    .uri(URI.create(fullUrl))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(json)
                    .retrieve()
                    .body(String.class);

            info.setInvoked(true);
            if (resp == null || resp.isBlank() || resp.trim().equals("{}")) {
                info.setVerdict("clean");
                info.setNote("Google Safe Browsing 未返回命中。");
            } else {
                info.setVerdict("threat");
                info.setNote("Google Safe Browsing 返回命中（原文已截断）：" + truncate(resp, 400));
            }
            return info;
        } catch (Exception e) {
            // 外部可选依赖失败 ⇒ 降级，绝不把本地结论带塌。
            info.setInvoked(true);
            info.setVerdict("error");
            info.setNote("调用 Google Safe Browsing 失败（已降级，不影响本地比对）：" + e.getMessage());
            log.warn("Safe Browsing 调用失败（已降级）：{}", e.getMessage());
            return info;
        }
    }

    private RestClient client() {
        if (http == null) {
            synchronized (this) {
                if (http == null) {
                    SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
                    f.setConnectTimeout(10_000);
                    f.setReadTimeout(15_000);
                    http = RestClient.builder().requestFactory(f).build();
                }
            }
        }
        return http;
    }

    private static String truncate(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }
}
