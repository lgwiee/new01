package com.smartrecruit.job.client;

import com.smartrecruit.job.dto.BossJobItem;
import com.smartrecruit.job.dto.BossSearchResponse;
import com.smartrecruit.job.dto.IngestRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

/**
 * 调用 Python 采集端（FastAPI，默认 http://127.0.0.1:8000）。
 *
 * <p><b>中文编码的坑（务必保持现在这种写法）：</b>
 * <ul>
 *   <li>用 {@code .uri(String)} 传字符串，Spring 的 UriBuilderFactory 会再编码一次 →
 *       中文城市名变成 {@code %25E9%95%BF...}，采集端解一层后仍是 {@code %E9%95%BF...}，
 *       报 {@code 未知城市}。</li>
 *   <li>用 {@code .uri(Function<UriBuilder, URI>)} 交给框架编码 → 实测 VALUES_ONLY 模式
 *       对查询参数值不生效，中文原样进请求行，uvicorn 直接回
 *       {@code 400 Invalid HTTP request received}。</li>
 * </ul>
 * 因此这里自己 encode 一次得到合法 ASCII 的 URL 字符串，再转成 {@link URI} 对象传入。
 * {@code RestClient.uri(URI)} 是原样赋值、不做二次加工，正好只编码一次。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BossApiClient {

    private final RestClient bossRestClient;

    @Value("${boss.api.base-url}")
    private String baseUrl;

    /** 平台标识（T23/P3）。目前只有 boss 有真实数据。 */
    public static final String PLATFORM_BOSS = "boss";
    public static final String PLATFORM_ZHILIAN = "zhilian";

    private static String platformOf(IngestRequest request) {
        String platform = request == null ? null : request.getPlatform();
        return (platform == null || platform.isBlank()) ? PLATFORM_BOSS : platform.trim();
    }

    /**
     * 按条件搜索职位，返回采集端清洗后的职位列表。
     *
     * <p>platform 取自 {@code request.getPlatform()}，缺省 {@code boss}。
     * 既有调用方不传 platform 时行为与 T23 之前完全一致。
     */
    public List<BossJobItem> search(IngestRequest request) {
        return search(request, platformOf(request));
    }

    /**
     * 指定平台搜索（T23/P3）。
     *
     * <p><b>为什么保留 BossApiClient 这个类名：</b>需求书允许"保留类名以免影响其他调用方"。
     * 改类名要动所有注入点，收益为零，风险不为零。
     *
     * @param platform boss / zhilian；为 null 或空时按 boss 处理
     */
    public List<BossJobItem> search(IngestRequest request, String platform) {
        String resolved = (platform == null || platform.isBlank()) ? PLATFORM_BOSS : platform.trim();

        UriComponentsBuilder builder = UriComponentsBuilder
                .fromHttpUrl(baseUrl + "/api/jobs/search")
                .queryParam("query", request.getQuery())
                .queryParam("pages", request.getPages() == null ? 1 : request.getPages())
                .queryParam("count", request.getCount() == null ? 15 : request.getCount())
                // 采集端目前忽略这个参数（FastAPI 忽略未声明的 query），
                // 透传是为了等它支持之后 Java 侧无需再改。
                .queryParam("platform", resolved);

        putIfNotBlank(builder, "city", request.getCity());
        putIfNotBlank(builder, "salary", request.getSalary());
        putIfNotBlank(builder, "experience", request.getExperience());
        putIfNotBlank(builder, "education", request.getEducation());

        // 翻页间隔透传给采集端，避免在风控敏感期用默认的小间隔猛拉
        if (request.getDelayMin() != null) {
            builder.queryParam("delay_min", request.getDelayMin());
        }
        if (request.getDelayMax() != null) {
            builder.queryParam("delay_max", request.getDelayMax());
        }

        // T108：带 JD 采集。只在明确开启时才传 with_detail ——
        // 采集端该参数默认 false，多传一个 false 只是把默认值又写了一遍；
        // 而一旦这里把默认值写成 true，"忘记改回来"就会变成每页慢 5 倍的隐蔽故障。
        if (Boolean.TRUE.equals(request.getWithDetail())) {
            builder.queryParam("with_detail", true);
            // detail_limit 不传：采集端口径是「0 = 与本页条数相同」，
            // 正是我们要的"这一页有多少补多少"，传死值反而会截断。
            // 详情间隔只在调用方显式给了才透传，否则用采集端的 4.0/6.0。
            if (request.getDetailDelayMin() != null) {
                builder.queryParam("detail_delay_min", request.getDetailDelayMin());
            }
            if (request.getDetailDelayMax() != null) {
                builder.queryParam("detail_delay_max", request.getDetailDelayMax());
            }
        }

        // encode() 之后一定是纯 ASCII，URI.create 安全
        URI uri = URI.create(builder.encode(StandardCharsets.UTF_8).toUriString());
        log.info("调用采集端: {}", uri);

        BossSearchResponse response;
        try {
            response = bossRestClient.get()
                    .uri(uri)
                    .retrieve()
                    .body(BossSearchResponse.class);
        } catch (RestClientResponseException e) {
            // 采集端用状态码区分故障类型（409=风控、401=登录态失效、400=参数非法），
            // 这里翻译成人话再往上抛，否则前端只能看到一个裸的 500
            throw new IllegalStateException(describeCollectorError(e), e);
        }

        if (response == null || !Boolean.TRUE.equals(response.getOk())) {
            log.warn("采集端返回异常: {}", response == null ? "空响应" : response.getError());
            return Collections.emptyList();
        }

        List<BossJobItem> items = response.getData();
        return items == null ? Collections.emptyList() : items;
    }

    /**
     * 把采集端的 HTTP 错误翻译成可操作的提示。
     * 其中 409（ACCOUNT_RISK）最关键：看到就必须停，不能重试。
     */
    private String describeCollectorError(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        String hint = switch (status) {
            case 409 -> "账号已被 BOSS 风控（code 36）。请【立即停止采集，不要重试】，"
                    + "用浏览器打开 zhipin.com 手动完成安全验证，恢复后用 "
                    + "boss login --cookie-source edge 免扫码重新登录";
            case 401 -> "采集端登录态失效，请在采集端执行 boss login --cookie-source edge 重新登录";
            case 400 -> "采集参数非法（城市名或薪资档位不在平台支持范围内）";
            case 500 -> "采集端内部错误，检查采集端日志";
            default -> "采集端返回异常状态";
        };
        String body = e.getResponseBodyAsString().replaceAll("\\s+", " ").trim();
        String suffix = body.isBlank() ? "" : "。采集端响应：" + abbreviate(body, 400);
        return "采集失败：HTTP " + status + "，" + hint + suffix;
    }

    private String abbreviate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength) + "...";
    }

    private void putIfNotBlank(UriComponentsBuilder builder, String name, String value) {
        if (value != null && !value.isBlank()) {
            builder.queryParam(name, value);
        }
    }
}
