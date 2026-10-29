package com.smartrecruit.admin.client;

import com.smartrecruit.admin.config.CrawlTimingProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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
 *
 * <h3>T115：读超时不再是一个常数</h3>
 * 改造前这里只有一个全局 {@code timeoutSeconds}（180s）。采集端的详情间隔调到 15–25s 之后
 * （风控红线，不许动），15 条详情的真实耗时是 225–375s —— 一个固定 180s 的超时**必然**把任务打死，
 * 这就是 {@code crawl_task} id=73 那条 {@code Read timed out} 的全部原因。
 *
 * <p>现在每次调用按"这次最多几条"现算超时（公式见 {@link CrawlTimingProperties#readTimeoutSeconds}），
 * 并按超时值缓存 {@link RestClient} —— 每个 RestClient 自带一份请求工厂，
 * 每调一次 new 一个既浪费又会让连接池形同虚设。
 */
@Slf4j
@Component
public class CollectorClient {

    private static final String SEARCH_PATH = "/api/jobs/search";
    private static final String DETAIL_PATH = "/api/jobs/detail";

    /**
     * 单页请求的<b>默认</b>条数（T101 之前这里是写死的唯一取值）。
     *
     * <p>它现在只是"调用方没说时要多少"的兜底，不再代表平台能力：
     * 各平台单页实际能返回多少由平台决定 —— BOSS 15 / 智联 20 / 猎聘 40
     * （见 {@code CrawlTaskServiceImpl#PLATFORM_PAGE_SIZE} 与采集端
     * {@code liepin_client.py:137}、{@code zhilian_client.py:297}）。
     */
    private static final int DEFAULT_PAGE_SIZE = 15;

    private final String baseUrl;
    private final CrawlTimingProperties timing;

    /**
     * 按读超时（秒）缓存 RestClient。
     *
     * <p>取值集合很小（不带详情恒为 180；带详情只有 210/510/900 这种随批大小变化的值），
     * 所以这张表实际只会有一两个条目，不存在无限增长。
     */
    private final Map<Integer, RestClient> clientsByTimeout = new ConcurrentHashMap<>();

    public CollectorClient(@Value("${collector.base-url}") String baseUrl,
                           CrawlTimingProperties timing) {
        this.baseUrl = baseUrl;
        this.timing = timing;
    }

    /**
     * 抓取指定页（条数取 {@link #DEFAULT_PAGE_SIZE}）。
     *
     * <p>保留这个重载是为了不让旧的调用点一下子全改；新代码请用带 count 的那个。
     */
    public List<Map<String, Object>> searchOnePage(String query, String city, int page, String platform) {
        return searchOnePage(query, city, page, platform, DEFAULT_PAGE_SIZE);
    }

    /**
     * 抓取指定页，并限定这一页最多要多少条（T101）。
     *
     * <p><b>count 是"总截断"而不是"页码大小"</b>：采集端拿到平台这一页的原始结果后
     * 才用 {@code collected[:count]} 截断（见 {@code api_server.py:523}）。
     * 所以传得比平台单页还小，就是主动丢掉这一页的后半部分 —— 并且
     * <b>它永远是从头截断，没有 offset 参数</b>，这也是 T115 不能靠"count=5 调三次"
     * 做分批的原因（那会把同 5 条抓三遍，详情请求翻 3 倍）。
     *
     * @param platform 采集平台：zhipin（BOSS 直聘）/ zhilian（智联招聘）/ liepin（猎聘）。
     * @param count    本页最多要多少条；应取 {@code min(剩余条数, 该平台单页条数)}
     */
    public List<Map<String, Object>> searchOnePage(String query, String city, int page,
                                                   String platform, int count) {
        return searchPage(query, city, page, platform, count, false).getItems();
    }

    /**
     * 抓取指定页，并带回采集端的「详情补 JD」执行情况（T108）。
     *
     * <p>为什么返回值要包一层 {@link PageResult} 而不是继续只给 data 数组：
     * 开了 {@code with_detail} 之后，采集端会在 {@code pagination.detail} 里说明
     * 补了几条、失败几条、<b>以及是否触发安全阀提前中止</b>（风控码 36/32 或连续 2 条失败）。
     * 那个 {@code aborted} 是"为什么这批 JD 是空的"的唯一答案 —— 只取 data 的话它被丢掉，
     * 任务会显示成"成功、0 条 JD"，属于把错误吞成正常。
     *
     * <p><b>T115 之后管理端不再走 withDetail=true 这条路</b>：采集端的详情只能补"前 N 条"，
     * 没法点名，也就没法把一页 15 条切成 5/5/5 三批。管理端改成"先拿列表、再逐条打
     * {@link #fetchDetail}，自己分批"，见 {@code CrawlTaskServiceImpl}。
     * 这个方法保留 withDetail 参数是为了让 {@link #readTimeoutSeconds} 的两条分支都能被单测覆盖，
     * 并且若有别的调用方想回到"一次补完"，超时也已经会按条数放大，不会再被 180s 打死。
     *
     * @param withDetail 是否让采集端逐条补 JD（仅 BOSS 支持）。false 时不传该参数。
     */
    public PageResult searchPage(String query, String city, int page, String platform,
                                 int count, boolean withDetail) {
        int effectiveCount = count <= 0 ? DEFAULT_PAGE_SIZE : count;
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(baseUrl + SEARCH_PATH)
                .queryParam("query", query)
                .queryParam("page", page)
                .queryParam("pages", 1)
                .queryParam("count", effectiveCount);
        if (city != null && !city.isBlank()) {
            builder.queryParam("city", city);
        }
        if (platform != null && !platform.isBlank()) {
            builder.queryParam("platform", platform);
        }
        if (withDetail) {
            // detail_limit 不传（0 = 与本页条数相同）；详情间隔沿用采集端默认 15–25s。
            // 读超时由下面 readTimeout 现算，跟着条数一起放大。
            builder.queryParam("with_detail", true);
        }

        // encode() 之后一定是纯 ASCII，URI.create 不会二次编码
        URI uri = URI.create(builder.encode(StandardCharsets.UTF_8).toUriString());
        // T158：带详情的那条路要按"批量补"的公式算超时（N 条详情串在一次请求里）。
        // 逐条路径（withDetail=false）仍旧是 180s，与 T115 以来逐字一致。
        int readTimeout = withDetail
                ? timing.batchDetailReadTimeoutSeconds(effectiveCount)
                : timing.readTimeoutSeconds(effectiveCount, false);
        log.info("调用采集端: {}（读超时 {}s，带详情={}）", uri, readTimeout, withDetail);

        Map<String, Object> response;
        try {
            response = clientFor(readTimeout).get()
                    .uri(uri)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {});
        } catch (ResourceAccessException e) {
            // T115/工单第 3 条：Read timed out 这种话不能直接丢给用户。
            // 原始异常留在日志里(带堆栈)，对外只给一句人话 + 关键数字。
            log.error("采集端请求超时或连接失败：uri={}, 读超时={}s, 条数={}", uri, readTimeout, effectiveCount, e);
            throw new CollectorTimeoutException(timeoutMessage(effectiveCount, readTimeout), e);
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

        return new PageResult(extractItems(response), extractDetailMeta(response));
    }

    /**
     * 按 {@code security_id} 取<b>单条</b>职位详情（T113 的端点，T115 起管理端也用它）。
     *
     * <h3>为什么管理端要自己逐条打详情，而不是让采集端 {@code with_detail} 一次补完</h3>
     * 采集端的 {@code with_detail} 只能补 {@code truncated[:limit]}，也就是<b>永远从第 1 条开始</b>，
     * 没有 offset。于是"一页 15 条拆成 3 批各 5 条"在采集端语境下不存在 ——
     * 用 {@code count=5} 连调三次拿到的是同 5 条，详情请求翻 3 倍（正撞在风控红线上）。
     * 有了本方法，Java 侧可以点名第 6–10 条，实现真正的分批：
     * <b>详情请求总次数与改造前一样（每条一次），间隔一样（15–25s），风险不增</b>。
     *
     * <h3>限流归谁</h3>
     * 本端点是一次原子调用，不 sleep、不排队（见采集端 {@code job_detail} 的注释）。
     * 批内的 15–25s 间隔由调用方（{@code CrawlTaskServiceImpl}）负责，那是风控红线。
     *
     * @return 永远不返回 null；"这条没补到"也用一个失败结果表示，让调用方决定是跳过还是中止
     */
    /**
     * 按 <b>平台岗位 ID</b> 取单条详情（T119：猎聘 JD 打通）。
     *
     * <p>为什么需要第二个入口：BOSS 的详情端点只认 {@code security_id}（一次性的加密串），
     * 而猎聘的 item 根本没有这个字段——它自带的是 {@code source_job_id}（T116 已 100% 回填）。
     * 采集端在 T118 已支持 {@code /api/jobs/detail?platform=liepin&job_id=...}，
     * 这里对齐那条契约，避免把猎聘 item 全部丢进 {@code skippedNoId}。
     *
     * <p>限流口径不变：间隔由调用方按平台决定（BOSS 15–25s / 猎聘 3–5s），本方法只发一次请求。
     */
    public DetailResult fetchDetailByPlatform(String platform, String jobId) {
        if (platform == null || platform.isBlank() || jobId == null || jobId.isBlank()) {
            return DetailResult.failed("NO_JOB_ID", "缺少平台岗位 ID，跳过");
        }
        try {
            // 与 fetchDetail 同口径：用 baseUrl 显式拼 URI（clientFor 没有配 baseUrl，
            // 用 uriBuilder lambda 会抛 IllegalArgumentException —— 这里踩过一次）。
            URI uri = URI.create(UriComponentsBuilder.fromUriString(baseUrl + DETAIL_PATH)
                    .queryParam("platform", platform)
                    .queryParam("job_id", jobId)
                    .encode(StandardCharsets.UTF_8)
                    .toUriString());
            int readTimeout = timing.readTimeoutSeconds(1, true);
            Map<String, Object> d = clientFor(readTimeout).get()
                    .uri(uri)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {
                    });
            if (d == null) {
                return DetailResult.failed("EMPTY_RESPONSE", "采集端返回空响应");
            }
            Object okFlag = d.get("ok");
            if (!Boolean.TRUE.equals(okFlag) && !"true".equals(String.valueOf(okFlag))) {
                Object err = d.get("error");
                String code = err == null ? "DETAIL_FAILED" : String.valueOf(err);
                return DetailResult.failed(code, "详情未取到（" + platform + "）");
            }
            Object data = d.get("data");
            if (!(data instanceof Map<?, ?> dm)) {
                return DetailResult.failed("NO_DATA", "采集端回 ok=true 但没有 data");
            }
            Object desc = dm.get("description");
            if (desc == null || String.valueOf(desc).isBlank()) {
                return DetailResult.failed("NO_DESCRIPTION", "采集端回 ok=true 但没有 description");
            }
            String text = String.valueOf(desc);
            if (text.length() < 80) {
                return DetailResult.failed("SHORT_DESCRIPTION", "正文过短（不足 80 字符）");
            }
            return DetailResult.ok(text);
        } catch (RestClientResponseException e) {
            return mapDetailHttpError(e, jobId);
        } catch (Exception e) {
            return DetailResult.failed("NETWORK", "请求采集端失败：" + e.getClass().getSimpleName());
        }
    }
    public DetailResult fetchDetail(String securityId) {
        String sid = securityId == null ? "" : securityId.trim();
        if (sid.isEmpty()) {
            return DetailResult.failed("NO_SECURITY_ID", "缺少 security_id，跳过");
        }

        URI uri = URI.create(UriComponentsBuilder.fromUriString(baseUrl + DETAIL_PATH)
                .queryParam("security_id", sid)
                .encode(StandardCharsets.UTF_8)
                .toUriString());
        // 单条详情的读超时：按 count=1 代入同一条公式（60 + 1×(25+5) = 90s）。
        // 不跟着批大小放大 —— 它是"一条"的超时，放大没有任何意义。
        int readTimeout = timing.readTimeoutSeconds(1, true);

        Map<String, Object> response;
        try {
            response = clientFor(readTimeout).get()
                    .uri(uri)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {});
        } catch (ResourceAccessException e) {
            // 单条详情超时**不中止整个任务**：它只是一条没补到 JD，
            // 列表数据本身是好的，把它整批丢掉才是浪费。（与下面 409/401 的处置刻意不同。）
            log.warn("单条详情请求超时：securityId={}, 读超时={}s", abbreviate(sid, 24), readTimeout, e);
            return DetailResult.failed("TIMEOUT",
                    "详情请求超时（" + readTimeout + "s 未返回），本条跳过、继续下一条");
        } catch (RestClientResponseException e) {
            return mapDetailHttpError(e, sid);
        }

        if (response == null) {
            return DetailResult.failed("EMPTY_RESPONSE", "采集端返回空响应");
        }
        if (!Boolean.TRUE.equals(response.get("ok"))) {
            Object error = response.get("error");
            String code = error instanceof Map<?, ?> m && m.get("code") != null
                    ? String.valueOf(m.get("code")) : "UNKNOWN";
            return DetailResult.failed(code, "详情未取到或正文过短（不足 80 字符）");
        }
        Object data = response.get("data");
        if (!(data instanceof Map<?, ?> d) || d.get("description") == null) {
            return DetailResult.failed("NO_DESCRIPTION", "采集端回 ok=true 但没有 description");
        }
        return DetailResult.ok(String.valueOf(d.get("description")));
    }

    /**
     * 详情端点的 HTTP 错误 → 该不该停掉整个任务。
     *
     * <p>状态码口径与采集端 {@code _CODE_PLAYBOOK} 对齐（api_server.py:167）：
     * <ul>
     *   <li>409 = 风控 36 / 账号异常 32 → <b>必须整体停</b>，继续请求只会把封禁拖长；</li>
     *   <li>401 = stoken 过期 37 → <b>必须整体停</b>，不重新登录怎么重试都没用；</li>
     *   <li>429 = 限频 9 → <b>整体停</b>，立刻重试等于加重；</li>
     *   <li>其它（400/500）→ 当"这一条没取到"，不影响后面的条。</li>
     * </ul>
     */
    private DetailResult mapDetailHttpError(RestClientResponseException e, String securityId) {
        int code = e.getStatusCode().value();
        String body = abbreviate(e.getResponseBodyAsString(), 160);
        log.warn("单条详情返回 HTTP {}：securityId={}, body={}", code, abbreviate(securityId, 24), body);
        return switch (code) {
            case 409 -> DetailResult.abort("ACCOUNT_RISK",
                    "采集被平台风控拦截（风控码 36/32），已停止后续详情请求；"
                            + "请用普通浏览器打开 zhipin.com 手动完成验证后再试");
            case 401 -> DetailResult.abort("UNAUTHORIZED",
                    "采集端登录态已失效，已停止后续详情请求；"
                            + "请执行 boss login --cookie-source edge 免扫码重新登录");
            case 429 -> DetailResult.abort("RATE_LIMITED",
                    "采集端触发限频（风控码 9），已停止后续详情请求；请冷却一段时间再试");
            default -> DetailResult.failed("HTTP_" + code, "详情接口返回 HTTP " + code + "：" + body);
        };
    }

    /**
     * 超时的人话版本（T115/工单第 3 条）。
     *
     * <p>改造前这句话是 Spring 的原文：{@code I/O error on GET "...": Read timed out} ——
     * 用户看不懂，也不知道下一步该干什么。现在把它换成"发生了什么 + 现在怎样 + 该怎么办"，
     * 并且带上两个关键数字（本批几条、等了多久），方便复现时对账。
     *
     * <p>包级可见是为了让单测直接钉死措辞（{@code CollectorClientMessageTest}）。
     */
    static String timeoutMessage(int count, int readTimeoutSeconds) {
        return "采集端响应超时（BOSS 详情较慢：本批 " + count + " 条、等了 " + readTimeoutSeconds
                + "s 仍未返回），本条任务已停止；建议把条数降到 5 或稍后重试";
    }

    private RestClient clientFor(int timeoutSeconds) {
        return clientsByTimeout.computeIfAbsent(timeoutSeconds, seconds -> {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            // 建连超时恒 10s：连不上是自己的问题（采集端没起/端口不通），不该跟着详情的慢一起等。
            factory.setConnectTimeout(Duration.ofSeconds(10));
            factory.setReadTimeout(Duration.ofSeconds(seconds));
            return RestClient.builder().requestFactory(factory).build();
        });
    }

    private List<Map<String, Object>> extractItems(Map<String, Object> response) {
        Object data = response.get("data");
        if (!(data instanceof List<?> list)) {
            return Collections.emptyList();
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) list;
        return items;
    }

    /**
     * 取 {@code pagination.detail}（T108）。没开 with_detail 时采集端给 null，
     * 这里返回 null —— 调用方据此区分"没开"与"开了但一条都没补成"。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> extractDetailMeta(Map<String, Object> response) {
        Object pagination = response.get("pagination");
        if (!(pagination instanceof Map<?, ?> p)) {
            return null;
        }
        Object detail = ((Map<String, Object>) p).get("detail");
        return detail instanceof Map<?, ?> d ? (Map<String, Object>) d : null;
    }

    /**
     * 一页的抓取结果：数据 + 采集端对「详情补 JD」的自述。
     *
     * <p>{@link #getAborted()} 是安全阀的出口，措辞由采集端给（如
     * "平台风控码 36，立即停止（不再继续请求）"、"连续 2 条详情失败，停止"），
     * 这里<b>只搬运不改写</b> —— 风控码是硬信息，Java 侧重新组织语言只会丢掉细节。
     */
    public static class PageResult {

        private final List<Map<String, Object>> items;
        private final Map<String, Object> detail;

        public PageResult(List<Map<String, Object>> items, Map<String, Object> detail) {
            this.items = items;
            this.detail = detail;
        }

        public List<Map<String, Object>> getItems() {
            return items;
        }

        /** {@code pagination.detail} 原样；未开启带 JD 采集时为 null。 */
        public Map<String, Object> getDetail() {
            return detail;
        }

        /** 安全阀触发原因；没触发或未开启时为 null。 */
        public String getAborted() {
            if (detail == null) {
                return null;
            }
            Object aborted = detail.get("aborted");
            if (aborted == null) {
                return null;
            }
            String text = String.valueOf(aborted).trim();
            return text.isEmpty() || "null".equals(text) ? null : text;
        }

        /** 本页成功补到 JD 的条数。 */
        public int getDetailOk() {
            return intOf(detail, "ok");
        }

        /** 本页尝试补 JD 的条数（拿不到 security_id 的会被采集端跳过，不计入）。 */
        public int getDetailAttempted() {
            return intOf(detail, "attempted");
        }

        /**
         * 本页失败的条数（T158）。
         *
         * <p>为什么不在这里用 {@code attempted - ok} 现算：采集端的三个数是它自己数的，
         * 拿两个相减等于在 Java 侧"重新定义"第三个 —— 一旦它哪天不算 {@code failed}
         * （比如被安全阀掐断的那条不计），这里的值就会与任务记录上的数对不上。
         */
        public int getDetailFailed() {
            return intOf(detail, "failed");
        }

        private static int intOf(Map<String, Object> map, String key) {
            if (map == null) {
                return 0;
            }
            Object value = map.get(key);
            return value instanceof Number number ? number.intValue() : 0;
        }
    }

    /**
     * 单条详情的结局：成功拿到正文 / 这一条没取到 / 必须整体停。
     *
     * <p>这三种结局必须分开：把"必须整体停"降级成"这一条没取到"，
     * 就会在风控状态下继续一条条打，把临时封禁拖成长期封禁。
     */
    public static class DetailResult {

        private final boolean ok;
        private final String description;
        private final String errorCode;
        private final String humanMessage;
        private final boolean abort;

        private DetailResult(boolean ok, String description, String errorCode,
                             String humanMessage, boolean abort) {
            this.ok = ok;
            this.description = description;
            this.errorCode = errorCode;
            this.humanMessage = humanMessage;
            this.abort = abort;
        }

        public static DetailResult ok(String description) {
            return new DetailResult(true, description, null, null, false);
        }

        /** 这一条没补到，但可以继续下一条。 */
        public static DetailResult failed(String errorCode, String humanMessage) {
            return new DetailResult(false, null, errorCode, humanMessage, false);
        }

        /** 风控/掉登录/限频 —— 必须停掉整个任务，不能再打详情。 */
        public static DetailResult abort(String errorCode, String humanMessage) {
            return new DetailResult(false, null, errorCode, humanMessage, true);
        }

        public boolean isOk() {
            return ok;
        }

        public String getDescription() {
            return description;
        }

        public String getErrorCode() {
            return errorCode;
        }

        public String getHumanMessage() {
            return humanMessage;
        }

        public boolean shouldAbort() {
            return abort;
        }
    }

    /**
     * 整个采集调用超时（列表或详情）。单独一个类型，是为了让上层能写
     * {@code catch (CollectorTimeoutException)} 做"超时"专属处置，
     * 而不是去匹配 message 字符串。
     */
    public static class CollectorTimeoutException extends RuntimeException {
        public CollectorTimeoutException(String message, Throwable cause) {
            super(message, cause);
        }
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
