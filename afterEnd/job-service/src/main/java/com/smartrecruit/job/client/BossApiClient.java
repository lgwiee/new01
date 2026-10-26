package com.smartrecruit.job.client;

import com.smartrecruit.job.dto.BossDetailResponse;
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
import java.net.URLEncoder;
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
    /**
     * 猎聘（T120）。采集端的 platform 取值是 {@code liepin}；注意<b>不是</b> {@code 猎聘}、
     * 也不是 {@code liepin.com} —— 采集端 {@code platforms.resolve()} 只认这张表里的 key。
     */
    public static final String PLATFORM_LIEPIN = "liepin";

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
     * T113：探测采集端是否具备「按 security_id 取单条详情」的能力。
     *
     * <h3>为什么探测 {@code /openapi.json}，而不是直接发一次详情请求试</h3>
     * 直接试会<b>消耗一次真实详情额度</b>（15~25s 的等待 + 一次风控暴露），
     * 而失败时还分不清"端点不存在"和"这条岗位取不到"。
     * FastAPI 自带 {@code /openapi.json}，读它只是本机一个 JSON GET，
     * <b>不触发任何采集</b>、不消耗任何额度 —— 是这件事上唯一零成本的探法。
     *
     * <h3>为什么不缓存探测结果</h3>
     * 缓存要失效策略：采集端重启后能力会变，而本服务不知道对方什么时候重启。
     * 每批探测一次的代价是一次本机 HTTP（几毫秒），比"缓存了 true 但对方其实没升级"
     * 导致的整批失败便宜得多。调用点也只在真要打详情之前——没有 BOSS 目标时根本不问。
     *
     * @return true = 采集端有该端点（可以只为目标岗位打详情）
     */
    public boolean supportsPerIdDetail() {
        try {
            String json = bossRestClient.get()
                    .uri(URI.create(baseUrl + "/openapi.json"))
                    .retrieve()
                    .body(String.class);
            boolean supported = json != null && json.contains("\"/api/jobs/detail\"");
            log.info("[T113] 采集端能力探测：/api/jobs/detail = {}", supported ? "可用" : "缺失");
            return supported;
        } catch (Exception e) {
            // 探测失败（采集端没起 / 老版本 FastAPI 没开 docs）一律当"不支持"：
            // 退回 with_detail 前缀模式，功能仍然可用，只是慢。
            log.warn("[T113] 采集端能力探测失败，退回批量前缀模式：{}", e.getMessage());
            return false;
        }
    }

    /**
     * T113：按 {@code security_id} 取单条详情。
     *
     * <p><b>限流不在这里做</b>：本方法是一次原子调用，调用方
     * （{@code JobIngestServiceImpl}）负责在两次调用之间等 15~25s。
     * 在这里 sleep 会让"重试一次"和"跑一批"都变得无法预测。
     *
     * @param securityId 列表 item 里的 {@code security_id}（约 200 字符的加密串）
     * @return 带 {@code description}（JD 正文）的 item；正文过短时采集端会回 ok=false
     * @throws IllegalStateException 采集端报错（含 409 风控 —— 上层必须<b>停止</b>而不是重试）
     */
    public BossJobItem detailBySecurityId(String securityId) {
        if (securityId == null || securityId.isBlank()) {
            throw new IllegalArgumentException("security_id 为空，无法取详情");
        }
        URI uri = URI.create(baseUrl + "/api/jobs/detail?security_id="
                + URLEncoder.encode(securityId, StandardCharsets.UTF_8));
        return fetchDetail(uri);
    }

    /**
     * T120：按<b>平台岗位 ID</b> 取单条详情（猎聘用）。
     *
     * <h3>为什么不复用 {@link #detailBySecurityId}</h3>
     * 猎聘的列表里<b>没有</b> {@code security_id}（那是 BOSS 的加密引用），它要的是
     * {@code job_id} —— 就是 URL 里那串数字，也是 {@code job.source_job_id}。
     * 两个平台的引用键不共用，采集端的 {@code /api/jobs/detail} 也是按 {@code platform}
     * 分支的；硬塞进同一个参数名只会让"传错了哪一边"变成运行期才发现的错。
     *
     * <h3>为什么还要传 {@code url}</h3>
     * 猎聘的详情页有 <b>{@code /job/} 与 {@code /a/}</b> 两种路径形态（库里 659 条两种都有），
     * 而采集端在拿不到 url 时只能按 {@code /job/<id>.shtml} 模板拼 —— {@code /a/} 的那批会
     * 404 成"已下线"。所以把库里那一行的真实 URL 带过去（采集端自己会校验域名，
     * 非 {@code liepin.com} 或非 https 的会被它忽略，不存在 SSRF 面）。
     * 传 null/空就退回模板拼装，行为与"没有 url"一致。
     *
     * <p><b>限流同样不在这里做</b>，与 {@link #detailBySecurityId} 一致：调用方负责间隔
     * （猎聘 3~5s，见 {@code DetailPacer#pauseLiepin}）。
     *
     * @param platform 平台键，目前只用于 {@code liepin}
     * @param jobId    平台岗位 ID（如 {@code 1985458557}）
     * @param url      可选：库里的详情页 URL
     * @throws IllegalStateException 采集端报错（429 限流 / 401 掉登录 / 其余按 ok=false 抛出）
     */
    public BossJobItem detailByPlatformId(String platform, String jobId, String url) {
        if (jobId == null || jobId.isBlank()) {
            throw new IllegalArgumentException("job_id 为空，无法取详情");
        }
        if (platform == null || platform.isBlank()) {
            throw new IllegalArgumentException("platform 为空，无法决定走哪条详情链路");
        }
        StringBuilder sb = new StringBuilder(baseUrl)
                .append("/api/jobs/detail?platform=")
                .append(URLEncoder.encode(platform.trim(), StandardCharsets.UTF_8))
                .append("&job_id=")
                .append(URLEncoder.encode(jobId.trim(), StandardCharsets.UTF_8));
        if (url != null && !url.isBlank()) {
            sb.append("&url=").append(URLEncoder.encode(url.trim(), StandardCharsets.UTF_8));
        }
        return fetchDetail(URI.create(sb.toString()));
    }

    /**
     * 详情请求的公共收口：发请求 + 错误翻译 + 信封判定。
     *
     * <p>两个平台的详情<b>返回信封是同一个形状</b>（{@code {ok, data, error}}），
     * 所以只有"怎么拼 URL"不同，判定逻辑没有理由写两遍 —— 写两遍就会出现
     * "BOSS 那条把 ok=false 当失败、猎聘那条忘了判"这种不对称。
     */
    private BossJobItem fetchDetail(URI uri) {
        BossDetailResponse response;
        try {
            response = bossRestClient.get()
                    .uri(uri)
                    .retrieve()
                    .body(BossDetailResponse.class);
        } catch (RestClientResponseException e) {
            // 与 search 同一套翻译：409/429 是风控/限流，看到就停，不要重试。
            throw new IllegalStateException(describeCollectorError(e), e);
        }
        if (response == null || !Boolean.TRUE.equals(response.getOk()) || response.getData() == null) {
            if (response == null || response.getError() == null) {
                throw new CollectorDetailException("详情未取到：空响应", null, null, null);
            }
            // T123：把 error.code 与 diagnostics.http_status 一起带上去。
            // 异常消息的拼法与 T113/T120 完全一致（"详情未取到：" + describe()），
            // 所以既有的 isJobGone / isRiskControl 文案判定一个字都不用改。
            throw new CollectorDetailException(
                    "详情未取到：" + response.getError().describe(),
                    response.getError().getCode(),
                    response.getError().httpStatus(),
                    response.getError().template());
        }
        return response.getData();
    }

    /**
     * 把采集端的 HTTP 错误翻译成可操作的提示。
     * 其中 409 / 429 最关键：看到就必须停，不能重试。
     *
     * <p>T120 补了 {@code 429}：猎聘把"限流/挑战页（wow.liepin.com/transit.html）"
     * 映射成 429 {@code RATE_LIMITED}，与 BOSS 的 409 是同一性质的事 ——
     * 文案必须同样明确"立刻停"，否则上层会把它当成"这一条取不到"continue 下去，
     * 在已经限流的状态上继续打请求。
     */
    private String describeCollectorError(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        String hint = switch (status) {
            case 409 -> "账号已被 BOSS 风控（code 36）。请【立即停止采集，不要重试】，"
                    + "用浏览器打开 zhipin.com 手动完成安全验证，恢复后用 "
                    + "boss login --cookie-source edge 免扫码重新登录";
            case 429 -> "猎聘返回限流/挑战页（RATE_LIMITED）。请【立即停止采集，不要重试、不要并发】，"
                    + "休息 30 分钟以上再试";
            case 401 -> "采集端登录态失效，请在采集端执行 boss login --cookie-source edge 重新登录";
            case 400 -> "采集参数非法（城市名或薪资档位不在平台支持范围内）";
            case 500 -> "采集端内部错误，检查采集端日志";
            case 501 -> "该平台没有详情端点（智联的检索响应自带正文），不要为本平台调 detail";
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
