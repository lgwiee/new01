package com.smartrecruit.match.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Python 采集端（FastAPI :8000）的 T221 调用入口：
 * <ul>
 *   <li>搜索：{@code GET /api/jobs/search?query=&city=&page=1&count=N}（采集端既有端点）</li>
 *   <li>发送：{@code POST /api/apply/send}（设计文档 §3 新增端点，由 DSH 在 Python 侧实现）</li>
 * </ul>
 *
 * <p><b>中文编码</b>沿用 admin/job 两个服务踩过坑后确定的写法：先 encode 成纯 ASCII，
 * 再用 {@code RestClient.uri(URI)} 原样发送。直接传字符串会被二次编码成
 * {@code %25E9%95%BF...}，采集端报"未知城市"。
 *
 * <p><b>绝不重试发送</b>：任何失败都只返回 {@link SendResult#failed}，
 * 由用户看到 failReason 后自己决定是否重试（重试仍要重新确认）。
 * 这点与采集端 §3 的"失败返回 sent:false、绝不重试发送"对齐。
 */
@Slf4j
@Component
public class CollectorApplyClient {

    private static final String SEARCH_PATH = "/api/jobs/search";
    private static final String SEND_PATH = "/api/apply/send";

    private final RestClient restClient;
    private final String baseUrl;

    public CollectorApplyClient(@Value("${collector.base-url:http://127.0.0.1:8000}") String baseUrl) {
        this.baseUrl = trimTrailingSlash(baseUrl);
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        // 搜索不带详情通常几秒；发送走 CDP 点按 + 回读 DOM，90s 是兜底上限。
        factory.setReadTimeout(Duration.ofSeconds(90));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    /** 触发一轮检索，返回采集端清洗后的岗位条目。采集端不可用时抛出异常，由 service 转成页面提示。 */
    public List<CollectorJobItem> search(String keyword, String city, int limit) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(baseUrl + SEARCH_PATH)
                .queryParam("query", keyword)
                .queryParam("page", 1)
                .queryParam("count", limit)
                .queryParam("platform", "zhipin");
        if (city != null && !city.isBlank()) {
            builder.queryParam("city", city);
        }
        URI uri = URI.create(builder.encode(StandardCharsets.UTF_8).toUriString());
        log.info("T221 调采集端检索：{}", uri);

        Object body = restClient.get().uri(uri).retrieve().body(Object.class);
        if (body instanceof List<?> list) {
            return parseItems(list);
        }
        if (!(body instanceof Map<?, ?> map)) {
            throw new IllegalStateException("采集端搜索返回了无法识别的结构");
        }
        Object ok = map.get("ok");
        if (ok != null && !Boolean.TRUE.equals(ok) && !"true".equals(String.valueOf(ok))) {
            throw new IllegalStateException("采集端搜索失败：" + str(map.get("error")));
        }
        Object data = map.get("data");
        if (data == null) {
            data = map.get("jobs");
        }
        if (data == null) {
            data = map.get("items");
        }
        return data instanceof List<?> list ? parseItems(list) : Collections.emptyList();
    }

    /**
     * 真实发送一条。body 严格按 T222 契约：{@code {jobUrl, message, confirmToken, userId}}。
     *
     * <p><b>{@code userId} 是必填的，而且只能来自服务端解析出的身份</b>：采集端用它
     * ①把 token 签名与这次请求绑定（签的是 {@code userId|jobUrl|exp}）、
     * ②按 {@code (userId, jobUrl)} 做 24h 去重（多用户共用采集器时各发各的）。
     * 传请求体里用户自报的值等于让调用方决定"替谁发送"，所以签名/调用处都必须用
     * Authorization 解析出来那个 id。
     *
     * <p>token 只在日志里打后 6 位 —— 它是一次性凭证，不该出现在明文日志里。
     */
    public SendResult send(Long userId, String jobUrl, String message, String confirmToken) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jobUrl", jobUrl);
        payload.put("message", message);
        payload.put("confirmToken", confirmToken);
        // 按契约样例发字符串（"userId":"42"）：采集端做 f-string 拼签名串，
        // 数字/字符串在 Python 侧 42 与 "42" 拼出来都是 "42"，发字符串与文档一致。
        payload.put("userId", userId == null ? null : String.valueOf(userId));
        log.info("T221 调采集端发送：userId={}, jobUrl={}, tokenTail={}",
                userId, abbreviate(jobUrl, 80), tail(confirmToken));
        try {
            // 用 exchange 而不是 retrieve().body()：4xx/5xx 的中文 reason 在响应体里，
            // retrieve 遇到非 2xx 直接抛异常，会把 409「24h 已发过」误判成普通失败。
            return restClient.post()
                    .uri(baseUrl + SEND_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .exchange((request, response) -> {
                        HttpStatusCode status = response.getStatusCode();
                        String raw = response.getBody() == null ? ""
                                : new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
                        return interpret(status.value(), raw);
                    });
        } catch (ResourceAccessException e) {
            // 断网 / 采集端没起：人话，不自动重试。
            return SendResult.failed("连接采集端失败（" + e.getClass().getSimpleName()
                    + "），请确认采集端已启动后重试");
        } catch (Exception e) {
            return SendResult.failed("调用采集端发送失败：" + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : "：" + e.getMessage()));
        }
    }

    /**
     * 把采集端的状态码 + 响应体翻译成 {@link SendResult}（契约 §返回）。
     *
     * <ul>
     *   <li>200 且 sent=true → 成功；200 但 sent=false（DOM 没回读到）也算失败；</li>
     *   <li>409 → {@code alreadySent}：契约要求后端置 SENT 并回「24 小时内已发过」；
     *       <b>绝不</b>当普通失败写 FAILED；</li>
     *   <li>400/403/500/502 → 失败，reason 取采集端中文说明（403 token 错、502 找不到输入框）。</li>
     * </ul>
     */
    private SendResult interpret(int status, String raw) {
        Map<String, Object> body;
        try {
            body = objectMapper.readValue(raw, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() { });
        } catch (Exception e) {
            body = null;
        }
        String reason = body == null ? null : str(body.get("reason"));
        String snippet = body == null ? null : str(body.get("snippet"));
        String at = body == null ? null : str(body.get("at"));
        String how = body == null ? null : str(body.get("how"));
        String url = body == null ? null : str(body.get("url"));
        Object detail = body == null ? null : body.get("detail");
        boolean sent = body != null && (Boolean.TRUE.equals(body.get("sent"))
                || "true".equals(String.valueOf(body.get("sent"))));

        if (status == 409) {
            return SendResult.alreadySent(reason == null || reason.isBlank()
                    ? "该岗位 24 小时内已发送过招呼语" : reason);
        }
        if (status == 200 && sent) {
            return SendResult.ok(snippet, at, how, url);
        }
        if (reason != null && !reason.isBlank()) {
            String suffix = (status == 502 && detail != null) ? "；detail=" + str(detail) : "";
            return SendResult.failed(reason + suffix);
        }
        return SendResult.failed("采集端返回 HTTP " + status
                + (raw.isBlank() ? "" : "：" + abbreviate(raw, 160)));
    }

    /** 解析采集端 JSON；直接初始化，避免为它改构造器签名（测试里会 new 本类）。 */
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper =
            new com.fasterxml.jackson.databind.ObjectMapper();

    // ==================== 结果类型 ====================

    /**
     * 发送结果：成功要有 snippet/at，失败要有 reason；409 单列 {@code alreadySent}（§3 契约）。
     *
     * <p>{@link #isSent()} 与 {@link #isAlreadySent()} 分开：两者都会让队列项变 SENT，
     * 但前者是"本次真的发了"，后者是"采集端说 24h 内已发过"—— 回执必须区分。
     */
    public static final class SendResult {
        private final boolean sent;
        private final boolean alreadySent;
        private final String snippet;
        private final String at;
        private final String how;
        private final String url;
        private final String reason;

        private SendResult(boolean sent, boolean alreadySent, String snippet, String at,
                           String how, String url, String reason) {
            this.sent = sent;
            this.alreadySent = alreadySent;
            this.snippet = snippet;
            this.at = at;
            this.how = how;
            this.url = url;
            this.reason = reason;
        }

        /** 200 + sent=true：本次真实发送成功。保留两参重载以兼容既有单测。 */
        public static SendResult ok(String snippet, String at) {
            return new SendResult(true, false, snippet, at, null, null, null);
        }

        public static SendResult ok(String snippet, String at, String how, String url) {
            return new SendResult(true, false, snippet, at, how, url, null);
        }

        /** 409：24h 内已发过，按契约置 SENT，但不是本次发的。 */
        public static SendResult alreadySent(String reason) {
            return new SendResult(false, true, null, null, null, null, reason);
        }

        public static SendResult failed(String reason) {
            return new SendResult(false, false, null, null, null, null, reason);
        }

        public boolean isSent() {
            return sent;
        }

        public boolean isAlreadySent() {
            return alreadySent;
        }

        public String getSnippet() {
            return snippet;
        }

        public String getAt() {
            return at;
        }

        public String getHow() {
            return how;
        }

        public String getUrl() {
            return url;
        }

        public String getReason() {
            return reason;
        }
    }

    // ==================== 解析采集端字段 ====================

    private static List<CollectorJobItem> parseItems(List<?> raw) {
        List<CollectorJobItem> items = new ArrayList<>();
        for (Object obj : raw) {
            if (!(obj instanceof Map<?, ?> m)) {
                continue;
            }
            CollectorJobItem item = new CollectorJobItem();
            item.setTitle(firstText(m, "title", "job_name", "jobName", "jobTitle"));
            item.setCompany(firstText(m, "company", "company_name", "companyName"));
            item.setSalary(firstText(m, "salary", "salary_desc", "salaryDesc"));
            item.setCity(firstText(m, "city", "city_name", "cityName"));
            item.setDistrict(firstText(m, "district", "district_name"));
            item.setSkills(parseSkills(m.get("skills")));
            item.setSourceUrl(firstText(m, "source_url", "sourceUrl", "job_url", "jobUrl", "url"));
            item.setPlatformJobId(firstText(m, "job_id", "jobId", "security_id", "securityId", "source_job_id"));
            if (hasText(item.getTitle())) {
                items.add(item);
            }
        }
        return items;
    }

    private static List<String> parseSkills(Object value) {
        if (!(value instanceof List<?> list)) {
            return Collections.emptyList();
        }
        List<String> skills = new ArrayList<>();
        for (Object o : list) {
            if (o != null && !String.valueOf(o).isBlank()) {
                skills.add(String.valueOf(o).trim());
            }
        }
        return skills;
    }

    private static String firstText(Map<?, ?> map, String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value != null && !String.valueOf(value).isBlank()) {
                return String.valueOf(value).trim();
            }
        }
        return null;
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String tail(String value) {
        if (value == null || value.length() <= 6) {
            return "***";
        }
        return "***" + value.substring(value.length() - 6);
    }

    private static String abbreviate(String text, int max) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String t = text.trim();
        return t.length() <= max ? t : t.substring(0, max) + "...";
    }

    private static String trimTrailingSlash(String value) {
        if (value == null || value.isBlank()) {
            return "http://127.0.0.1:8000";
        }
        String v = value.trim();
        return v.endsWith("/") ? v.substring(0, v.length() - 1) : v;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
