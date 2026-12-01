package com.smartrecruit.match.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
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
 *   <li>T230 主动找来的会话：{@code POST /api/apply/inbound/sync}（只读，由 DSH 在 Python 侧实现）</li>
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
    /** T230：拉「谁来找我」（采集端只读端点，由 DSH 在 Python 侧实现）。 */
    private static final String INBOUND_PATH = "/api/apply/inbound/sync";

    private final RestClient restClient;
    private final String baseUrl;

    public CollectorApplyClient(@Value("${collector.base-url:http://127.0.0.1:8000}") String baseUrl) {
        this.baseUrl = trimTrailingSlash(baseUrl);
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        // 搜索不带详情通常几秒；发送走 CDP 点按 + 回读 DOM，90s 是兜底上限。
        factory.setReadTimeout(Duration.ofSeconds(90));
        // T231：JDK 的 HttpURLConnection 在**流式**发送（Map 体默认走 chunked）时读不了 401/407 响应，
        // 会抛 HttpRetryException("cannot retry due to server authentication, in streaming mode")，
        // 于是采集端明明回了「令牌无效」，这边却只能报「未收到采集端回执」。
        // 关掉流式输出后请求体整块写出，401/403 的中文原因就能正常读出来。
        factory.setOutputStreaming(false);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    /** 触发一轮检索，返回采集端清洗后的岗位条目。采集端不可用时抛出异常，由 service 转成页面提示。 */
    public List<CollectorJobItem> search(String keyword, String city, int limit) {
        return search(new SearchQuery("zhipin", keyword, city, null, null, null, limit), false);
    }

    public record SearchQuery(String platform, String keyword, String city, String salary,
                              String experience, String education, int limit) {
    }

    public List<CollectorJobItem> search(SearchQuery query) {
        try {
            return search(query, true);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            String reason = switch (status) {
                case 400, 422 -> "平台无法使用本轮检索条件，请检查条件后重试";
                case 401, 403 -> "平台登录或授权已失效，请检查采集工具的登录状态后重试";
                case 409 -> "岗位平台要求暂停检索，请在平台核对账号状态";
                case 429 -> "平台暂时限制检索频率，请等待恢复";
                case 501 -> "当前采集工具尚未接通这个平台的检索";
                default -> "采集端未能取得该平台岗位（HTTP " + status + "）";
            };
            boolean retryable = status != 400 && status != 409 && status != 422 && status != 429 && status != 501;
            throw new SearchFailure(reason, retryable, e);
        } catch (ResourceAccessException e) {
            throw new SearchFailure("采集端未响应，请检查采集工具是否正在运行", true, e);
        }
    }

    public static final class SearchFailure extends IllegalStateException {
        private final boolean retryable;

        public SearchFailure(String message, boolean retryable, Throwable cause) {
            super(message, cause);
            this.retryable = retryable;
        }

        public boolean retryable() {
            return retryable;
        }
    }

    private List<CollectorJobItem> search(SearchQuery query, boolean strictResponse) {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("query", query.keyword());
        parameters.put("page", "1");
        int count = query.limit();
        if (strictResponse) {
            int pageSize = switch (query.platform()) {
                case "zhilian" -> 20;
                case "liepin" -> 40;
                default -> 15;
            };
            int pages = Math.min(5, 1 + Math.max(0, query.limit() - 1) / pageSize);
            parameters.put("pages", String.valueOf(pages));
            // 取足已查询页容量，留给上层过滤和去重后再限制本轮候选条数。
            count = Math.min(100, pages * pageSize);
        }
        parameters.put("count", String.valueOf(count));
        parameters.put("platform", query.platform());
        parameters.put("city", query.city());
        parameters.put("salary", query.salary());
        parameters.put("experience", query.experience());
        parameters.put("education", query.education());
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(baseUrl + SEARCH_PATH);
        parameters.forEach((name, value) -> {
            if (hasText(value)) {
                builder.queryParam(name, "{" + name + "}");
            }
        });
        // 值按 URI 模板变量编码，C++ 的加号到采集端仍是加号。
        URI uri = builder.encode(StandardCharsets.UTF_8).buildAndExpand(parameters).toUri();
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
        if (data instanceof List<?> list) {
            return parseItems(list);
        }
        if (strictResponse) {
            throw new IllegalStateException("采集端返回了无法识别的岗位数据");
        }
        return Collections.emptyList();
    }

    /** 发出用户已确认的单条文案。userId 来自服务端认证身份。 */
    public SendResult send(Long userId, String jobUrl, String message, String confirmToken) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jobUrl", jobUrl);
        payload.put("message", message);
        payload.put("confirmToken", confirmToken);
        // 按契约样例发字符串（"userId":"42"）：采集端做 f-string 拼签名串，
        // 数字/字符串在 Python 侧 42 与 "42" 拼出来都是 "42"，发字符串与文档一致。
        payload.put("userId", userId == null ? null : String.valueOf(userId));
        log.info("调用采集端发送，userId={}, jobUrl={}", userId, abbreviate(jobUrl, 80));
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
            return SendResult.failed("未收到采集端回执，请先核对会话记录和采集端状态");
        } catch (Exception e) {
            return SendResult.failed("调用采集端发送失败：" + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : "：" + e.getMessage()));
        }
    }

    /** 采集端明确拒绝（401 令牌 / 403 绑定不一致）：要原样告诉前端"是谁无权"，不能当成 500。 */
    public static class CollectorRejectedException extends RuntimeException {
        private final int status;

        public CollectorRejectedException(int status, String reason) {
            super(reason);
            this.status = status;
        }

        public int getStatus() {
            return status;
        }
    }

    /**
     * T230：拉「谁来找我」—— 会话列表里对方的姓名/公司/岗位/薪资/城市 + 最后一句。
     *
     * <p>采集端契约（{@code api_server.py#apply_inbound_sync}，只读，不发送、不新建会话）：
     * <pre>
     *   POST /api/apply/inbound/sync   {"userId": "5", "token": "<exp.sig>", "limit": 10, "withJobUrl": true}
     *   200  {"ok": true,  "count": N, "items": [...], "at": "yyyy-MM-dd HH:mm:ss"}
     *   401  {"ok": false, "reason": "入站同步令牌已过期/校验失败", "items": []}
     *   403  {"ok": false, "reason": "登录的招聘账号与当前用户绑定不一致", "items": []}
     *   502  {"ok": false, "reason": "读取会话失败: …", "items": []}
     *   503  {"ok": false, "reason": "采集端未配置已启动浏览器的调试端口"}
     * </pre>
     * item：{@code peerName / company / role / lastMessage / at / jobTitle / salary / city / jobUrl}，
     * 单条读取失败时是 {@code {"error": "...", "index": n}}（会被跳过）。
     *
     * <p><b>和 send 一样用 exchange 而不是 retrieve()</b>：502/503 的人话原因在响应体里，
     * retrieve 遇非 2xx 直接抛，会把"采集端没起"误报成一句看不懂的 HTTP 错误。
     *
     * <p><b>失败就抛，不返回空列表</b>：空列表和"没拉到"在 service 里是同一条路（不落库），
     * 但页面上必须能区分"没有人找我"和"采集端没开"—— 所以这里抛带原因的异常。
     */
    public List<CollectorInboundItem> inbound(Long userId, String token, int limit) {
        Map<String, Object> payload = new LinkedHashMap<>();
        // T231 P1：采集端是共享的，必须带上"谁在读"与一次性令牌，
        // 否则它会拿同一个已登录 BOSS 账号的会话写进任何人的队列。
        payload.put("userId", String.valueOf(userId));
        payload.put("token", token);
        payload.put("limit", limit);
        payload.put("withJobUrl", true);
        log.info("T230 调采集端拉取「谁来找我」：userId={}, limit={}", userId, limit);
        try {
            return restClient.post()
                    .uri(baseUrl + INBOUND_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        String raw = response.getBody() == null ? ""
                                : new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
                        Map<String, Object> body;
                        try {
                            body = objectMapper.readValue(raw,
                                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() { });
                        } catch (Exception e) {
                            body = null;
                        }
                        String reason = body == null ? null : str(body.get("reason"));
                        boolean ok = status == 200 && body != null && Boolean.TRUE.equals(body.get("ok"));
                        if (status == 401 || status == 403) {
                            // 采集端已经说清是"令牌/绑定"问题：原样带出去，别让前端看到 500
                            throw new CollectorRejectedException(status,
                                    hasText(reason) ? reason : "采集端拒绝本次同步（HTTP " + status + "）");
                        }
                        if (!ok) {
                            String why = hasText(reason) ? reason
                                    : "采集端返回 HTTP " + status + (raw.isBlank() ? "" : "：" + abbreviate(raw, 160));
                            throw new IllegalStateException(why);
                        }
                        Object items = body.get("items");
                        return items instanceof List<?> list ? CollectorInboundItem.parse(list) : Collections.emptyList();
                    });
        } catch (ResourceAccessException e) {
            // 断网 / 采集端没起：人话 + 抛出（不落库、不假装"没人找我"）。
            throw new IllegalStateException("未收到采集端回执，请先确认采集端已启动", e);
        }
    }

    /** 只接受经会话回读或本地发送记录确认的回执。 */
    SendResult interpret(int status, String raw) {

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
        if (status == 409 && body != null && Boolean.TRUE.equals(body.get("alreadySent")) && at != null) {
            return SendResult.alreadySent(reason == null || reason.isBlank()
                    ? "该岗位 24 小时内已发送过招呼语" : reason, at);
        }
        if (status == 200 && body != null && Boolean.TRUE.equals(body.get("sent"))
                && Boolean.TRUE.equals(body.get("appeared"))) {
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
        public static SendResult alreadySent(String reason, String at) {
            return new SendResult(false, true, null, at, null, null, reason);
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
            item.setExperience(firstText(m, "experience", "jobExperience"));
            item.setEducation(firstText(m, "education", "jobDegree", "degree"));
            item.setDescription(firstText(m, "description"));
            item.setDistrict(firstText(m, "district", "district_name"));
            item.setIndustry(firstText(m, "industry"));
            item.setScale(firstText(m, "scale", "company_scale"));
            item.setStage(firstText(m, "stage"));
            item.setSkills(parseStringList(m.get("skills")));
            item.setWelfare(parseStringList(m.get("welfare")));
            item.setFilterMismatch(parseStringList(m.get("filter_mismatch")));
            item.setSourceUrl(firstText(m, "source_url", "sourceUrl", "job_url", "jobUrl", "url"));
            item.setPlatformJobId(firstText(m, "job_id", "jobId", "source_job_id", "security_id", "securityId"));
            item.setSecurityId(firstText(m, "security_id", "securityId"));
            if (hasText(item.getTitle())) {
                items.add(item);
            }
        }
        return items;
    }

    private static List<String> parseStringList(Object value) {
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
