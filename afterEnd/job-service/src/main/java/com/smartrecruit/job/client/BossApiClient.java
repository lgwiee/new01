package com.smartrecruit.job.client;

import com.smartrecruit.job.dto.BossDetailResponse;
import com.smartrecruit.job.dto.BossJobItem;
import com.smartrecruit.job.dto.BossSearchResponse;
import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.platform.Platforms;
import com.smartrecruit.job.platform.SearchResult;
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
import java.util.ArrayList;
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

    /**
     * T158：带详情请求的读超时（秒）。
     *
     * <p>为什么不能沿用 {@link RestClientConfig#bossRestClient()} 那个 180s：
     * 带 {@code with_detail} 时一次请求里串了 N 条详情，间隔 15~25s + 每条自身约 25s，
     * <b>实测 5 条 = 208s</b>（T158 前置测量，报告 {@code T158-带JD采集路径对比.md}）。
     * 15 条按同一条实测节奏推算 ≈ 600s。180s 用来打这种请求，必炸在 Read timed out 上，
     * 而现象是"任务失败、但采集端已经把额度花掉了"——最难解释的一种失败。
     *
     * <p>默认 900s 与 admin 侧 {@code CrawlTimingProperties} 的上限一致；
     * 它是<b>兜底</b>而不是预期耗时，正常 5 条一批远到不了这个数。
     */
    @Value("${boss.api.detail-batch-read-timeout-seconds:900}")
    private int detailBatchReadTimeoutSeconds;

    private static final int CONNECT_TIMEOUT_MS = 10_000;

    /**
     * 带详情专用的 RestClient（懒建）。
     *
     * <p><b>为什么不加一个 Bean 注入进来</b>：{@code BossApiClient} 的构造器是
     * {@code @RequiredArgsConstructor} 单参形式，测试里 {@code new BossApiClient(rc)} 建了一堆
     * （{@code PlatformScraperEquivalenceT151Test} / {@code PlatformScraperRegistryTest} /
     * 分页守卫的假客户端）。为一个只在"开带详情"时才用到的客户端去改构造器签名，
     * 会让那些用例全部失效 —— 收益是零（少三行懒加载），代价是一批本来在验别的东西的断言。
     */
    private volatile RestClient detailBatchRestClient;

    /*
     * T151：这里的 PLATFORM_BOSS / PLATFORM_LIEPIN / PLATFORM_ZHILIAN 三个常量已经删掉，
     * 平台名的唯一定义搬到 {@link Platforms}（含 {@code zhipin → boss} 的归一）。
     *
     * 为什么值得搬：这三个常量被 JobIngestServiceImpl 引用了 8 处（判来源、判直取、
     * 挑探测岗位），于是"平台"这个概念在本服务里有两个出处；而其中
     * {@code PLATFORM_ZHILIAN} **从来没有被任何代码引用过** —— 摆在那里只会让人以为
     * 智联已经有了专属分支。现在加平台不需要来这里加常量。
     */

    private static String platformOf(IngestRequest request) {
        String platform = request == null ? null : request.getPlatform();
        return (platform == null || platform.isBlank()) ? Platforms.BOSS : platform.trim();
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
     * <p><b>行为保持与历史完全一致：不传 {@code page}（采集端默认从第 1 页起），
     * 一次性把 {@code pages} 交给采集端，由采集端内部循环翻页。</b>
     * JD 回填定位（{@code JobIngestServiceImpl:1825}）等既有调用方依赖的就是这个语义，
     * 本方法只做"拼 URL + 发请求 + 取 data"的收口，<b>不许改语义</b>。
     * 逐页驱动 + 「不足一页即终止」守卫见 {@link #searchWithPageGuard(IngestRequest)}。
     *
     * @param platform boss / zhilian；为 null 或空时按 boss 处理
     */
    public List<BossJobItem> search(IngestRequest request, String platform) {
        String resolved = (platform == null || platform.isBlank()) ? Platforms.BOSS : platform.trim();
        int pages = request.getPages() == null ? 1 : request.getPages();
        int count = request.getCount() == null ? 15 : request.getCount();
        UriComponentsBuilder builder = baseSearchBuilder(request, resolved, DETAIL_LIMIT_LEGACY_CAP)
                .queryParam("pages", pages)
                .queryParam("count", count);
        return fromData(doSearch(builder, Boolean.TRUE.equals(request.getWithDetail())));
    }

    /**
     * T148-P1①：「不足一页即终止」分页守卫（对标 JobSpy / maimai_cat 的天然终止信号）。
     *
     * <h3>为什么落在这里（详见报告 §定位）</h3>
     * 更自然的落点是采集端 {@code platforms.py} 的分页循环（:8000）与 admin 的 crawl 分页
     * （:8085）；但工单约束明确<b>不许改动/重启这两个进程</b>。job-service 的 {@code /ingest}
     * 是约束内唯一能"逐页看清返回条数"的地方——于是把原先「一次请求 {@code pages=N} 拿整批」
     * 改成「逐页请求 + 守卫」，让 JobSpy 的天然终止信号在此生效。
     *
     * <h3>守卫逻辑（出现任一即提前终止，避免对"已经到底"的关键词继续发无意义请求）</h3>
     * <ol>
     *   <li><b>不足一页即终止</b>（核心）：本页返回条数 &lt; 平台每页固定条数（15，见
     *       {@link IngestRequest#pages} 注释）→ 已经到底，停；</li>
     *   <li>空页 → 停（天然终止信号）；</li>
     *   <li>采集端 {@code pagination.has_more=false} → 停；</li>
     *   <li>已攒够 {@code count} 条 → 停（避免抓了又被截断的无意义请求）。</li>
     * </ol>
     *
     * <p>每页请求固定 {@code pages=1}（采集端 {@code page} 参数为 1-based，从第 1 页起），
     * 单页 {@code count} 顶到「至少一页」以保证整页不被截断、也才能正确判断"不足一页"。
     * 最后按 {@code count} 截断，与旧 {@link #search} 的返回口径一致。
     *
     * <p><b>不改正常入库行为</b>：旧 {@code search(pages=N)} 拿到的也是"前 N×15 条里的前 count 条"，
     * 本方法返回的是同一批数据的前 count 条（顺序一致），只是少请求了"已经到底之后"的页。
     */
    public List<BossJobItem> searchWithPageGuard(IngestRequest request) {
        return searchWithPageGuard(request, platformOf(request));
    }

    public List<BossJobItem> searchWithPageGuard(IngestRequest request, String platform) {
        return searchWithPageGuardMeta(request, platform).items();
    }

    /**
     * T151：「分页守卫」的<b>带元信息</b>版本 —— 条数之外还告诉调用方
     * 发了几页、平台还有没有更多、因为哪一条停了。
     *
     * <h3>为什么要拆出这个方法</h3>
     * 守卫的三个事实（{@code pagesFetched} / {@code hasMore} / {@code stopReason}）
     * 改造前在循环里算完就丢了，{@link #searchWithPageGuard} 只交出 {@code List}。
     * 于是"这次采集为什么只有 8 条""额度该结算几页"这类问题只能去数日志。
     * T151 的 {@code SearchResult} 要带分页元信息，所以把它们作为返回值给出。
     *
     * <p><b>行为一个字节都没改</b>：{@link #searchWithPageGuard} 现在就是这个方法的
     * {@code .items()}，与改造前逐行等价（T148 的既有用例
     * {@code BossApiClientPageGuardTest} 原样通过）。
     */
    public PageGuardedSearch searchWithPageGuardMeta(IngestRequest request, String platform) {
        String resolved = (platform == null || platform.isBlank()) ? Platforms.BOSS : platform.trim();
        int pages = request.getPages() == null ? 1 : request.getPages();
        int wantCount = request.getCount() == null ? 15 : request.getCount();
        // 单页请求的 count 至少顶到一页，避免采集端在单页内就截断
        // （否则拿不到整页、也没法判断"不足一页"）。
        int pageCap = Math.max(wantCount, PLATFORM_PAGE_SIZE);

        List<BossJobItem> collected = new ArrayList<>();
        int requestedPages = 0;
        SearchResult.StopReason stopReason = SearchResult.StopReason.PAGE_LIMIT;
        boolean hasMore = false;
        // T158：把每页 pagination.detail 累加起来（条数相加、aborted 留第一个）。
        // 没开带 JD 时每页都是 null → 累计值恒为 EMPTY，与改造前一致。
        SearchResult.DetailMeta detailMeta = SearchResult.DetailMeta.EMPTY;
        log.info("[T148] 分页守卫启动：query={}, platform={}, pages上限={}, 目标条数={}",
                request.getQuery(), resolved, pages, wantCount);
        for (int page = 1; page <= pages; page++) {
            BossSearchResponse resp = doSearchPage(request, resolved, page, pageCap);
            requestedPages++;
            if (resp == null || !Boolean.TRUE.equals(resp.getOk()) || resp.getData() == null) {
                log.warn("[T148] 分页守卫：第 {} 页采集端异常（ok={}），提前终止",
                        page, resp == null ? "空" : resp.getOk());
                stopReason = SearchResult.StopReason.COLLECTOR_ERROR;
                break;
            }
            // T158：这一页的 detail 自述先收下 —— 即使下面因"不足一页"提前终止，
            // 这一页真实发生过的详情请求也已经被采集端花掉了，不能不记账。
            detailMeta = detailMeta.plus(SearchResult.DetailMeta.of(
                    resp.getPagination() == null ? null : resp.getPagination().getDetail(),
                    firstJdErrorOf(resp.getData())));
            List<BossJobItem> pageItems = resp.getData();
            if (pageItems.isEmpty()) {
                log.info("[T148] 分页守卫：第 {} 页返回空，提前终止（天然终止信号）", page);
                stopReason = SearchResult.StopReason.EMPTY_PAGE;
                break;
            }
            collected.addAll(pageItems);
            // T158：安全阀触发 → 立刻终止，不再发下一页。
            // 放在"不足一页"判定**之前**：风控/掉登录比"已经到底"更重要，
            // 那两种情况下继续翻页是加重问题，而不是"少抓几条"。
            // 注意本页数据仍然保留 —— 列表本身是好的，采集端也已经把额度花掉了。
            if (detailMeta.getAborted() != null) {
                log.warn("[T158] 分页守卫：第 {} 页详情触发安全阀，提前终止（不再发下一页）：{}",
                        page, detailMeta.getAborted());
                stopReason = SearchResult.StopReason.DETAIL_ABORTED;
                break;
            }
            // 核心守卫：本页不足一页 = 已经到底
            if (pageItems.size() < PLATFORM_PAGE_SIZE) {
                log.info("[T148] 分页守卫：第 {} 页仅 {} 条 < 每页 {} 条，提前终止（不足一页即终止）",
                        page, pageItems.size(), PLATFORM_PAGE_SIZE);
                stopReason = SearchResult.StopReason.SHORT_PAGE;
                break;
            }
            // 采集端已明确无更多 → 终止
            Boolean pageHasMore = resp.getPagination() == null ? null : resp.getPagination().getHasMore();
            if (Boolean.FALSE.equals(pageHasMore)) {
                log.info("[T148] 分页守卫：第 {} 页采集端 has_more=false，提前终止", page);
                stopReason = SearchResult.StopReason.NO_MORE;
                break;
            }
            // 已经攒够目标条数 → 不必再翻（避免抓了又截断的无意义请求）
            if (collected.size() >= wantCount) {
                log.info("[T148] 分页守卫：已攒够 {} 条，提前终止", wantCount);
                stopReason = SearchResult.StopReason.COUNT_REACHED;
                hasMore = true; // 平台侧还有，是我们不要了
                break;
            }
            // 走到这里说明"本页满页 + 平台没说没有更多 + 还没攒够"：
            // 若这是最后一页（页数上限用完），平台那边仍然可能有数据。
            if (page == pages) {
                stopReason = SearchResult.StopReason.PAGE_LIMIT;
                hasMore = true;
            }
        }
        if (collected.size() > wantCount) {
            collected = collected.subList(0, wantCount);
        }
        log.info("[T148] 分页守卫结束：实际请求 {} 页（上限 {}），返回 {} 条，停止原因 {}，还有更多={}，{}",
                requestedPages, pages, collected.size(), stopReason, hasMore, detailMeta);
        return new PageGuardedSearch(collected, requestedPages, hasMore, stopReason, detailMeta);
    }

    /**
     * 分页守卫的结果：列表 + 三个只有循环内部才知道的事实 + 详情执行情况（T158）。
     *
     * <p>{@code StopReason} 复用 {@code platform.SearchResult} 里的那个枚举 ——
     * 概念是同一个（"为什么停下"），复制一份只会多出一个需要同步维护的映射。
     */
    public record PageGuardedSearch(List<BossJobItem> items, int pagesFetched,
                                    boolean hasMore, SearchResult.StopReason stopReason,
                                    SearchResult.DetailMeta detail) {
    }

    // ─────────────────────────── 以下为两个 search 共用的收口 ───────────────────────────

    /** 平台每页固定条数（见 {@link IngestRequest#pages} 注释："每页平台固定 15 条"）。 */
    static final int PLATFORM_PAGE_SIZE = 15;

    /**
     * 一次性抓多页时 {@code detail_limit} 的上限。
     *
     * <p>取 50 是因为<b>采集端自己就把 limit 夹在 50</b>
     * （{@code api_server.py:752} {@code min(limit, len(truncated), 50)}），
     * 即改造前 {@code limit = len(truncated)} 的实际天花板就是 50。
     * 这里显式写 50 是为了让"改造前会补多少条"在新代码里一眼可读，不是为了改变它。
     */
    static final int DETAIL_LIMIT_LEGACY_CAP = 50;

    /**
     * 拼装 search 请求的公共部分（除 page/pages/count 外所有参数），
     * 两个 search 方法都在此基础上补 page/pages/count。
     *
     * @param detailCap 本次 {@code detail_limit} 的上限：单页路径用 {@link #PLATFORM_PAGE_SIZE}
     *                  （一页最多就 15 条），多页一次性路径用 {@link #DETAIL_LIMIT_LEGACY_CAP}
     */
    private UriComponentsBuilder baseSearchBuilder(IngestRequest request, String resolved, int detailCap) {
        UriComponentsBuilder builder = UriComponentsBuilder
                .fromHttpUrl(baseUrl + "/api/jobs/search")
                .queryParam("query", request.getQuery())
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
            // T158：detail_limit 必须显式给，理由见 {@link #detailLimitOf}。
            builder.queryParam("detail_limit", detailLimitOf(request, detailCap));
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
        return builder;
    }

    /** 发一次单页请求（page 为 1-based；pages 固定 1；count=pageCap），返回原始信封。 */
    BossSearchResponse doSearchPage(IngestRequest request, String resolved, int page, int pageCap) {
        UriComponentsBuilder builder = baseSearchBuilder(request, resolved, PLATFORM_PAGE_SIZE)
                .queryParam("page", page)
                .queryParam("pages", 1)
                .queryParam("count", pageCap);
        return doSearch(builder, Boolean.TRUE.equals(request.getWithDetail()));
    }

    /**
     * T158：{@code detail_limit} 取"本次真正想要的条数"，而不是默认的整页。
     *
     * <h3>为什么必须显式传（这条关系到额度，不只是速度）</h3>
     * 采集端的口径是 {@code limit = detail_limit > 0 ? detail_limit : len(truncated)}，
     * 即<b>不传就等于"这一页有多少补多少"</b>。而分页守卫为了判断"不足一页"，
     * 单页 {@code count} 恒定顶到 {@link #PLATFORM_PAGE_SIZE}（15）——
     * 于是 {@code count=5} 的调用会变成"要 5 条列表、却补 15 条详情"，
     * <b>一次吃光 3 倍的详情额度</b>（BOSS 详情是本链路上最贵的资源）。
     *
     * <p>传了之后：单页路径 {@code count=5} → 只补 5 条；多页路径 {@code count=60}
     * → 50（采集端自己的上限），与改造前 {@code limit=len(truncated)} 的实际效果一致。
     *
     * @param cap 本次的封顶（单页 15 / 多页 50），见各调用点
     */
    static int detailLimitOf(IngestRequest request, int cap) {
        int want = request.getCount() == null ? PLATFORM_PAGE_SIZE : request.getCount();
        return Math.max(1, Math.min(want, cap));
    }

    /**
     * HTTP 收口：编码、发请求、错误翻译。信封异常（ok=false / 空）时返回 null，由调用方决定怎么停。
     *
     * <p>T158：{@code withDetail} 决定用哪一档读超时。带详情时<b>一次请求里串了 N 条详情</b>
     * （实测 5 条约 208s），而 {@link RestClientConfig} 那个 180s 的读超时是给"纯列表 + 单条详情"
     * 的短请求配的 —— 用它必然把批量补 JD 打死在超时上。
     */
    private BossSearchResponse doSearch(UriComponentsBuilder builder, boolean withDetail) {
        // encode() 之后一定是纯 ASCII，URI.create 安全
        URI uri = URI.create(builder.encode(StandardCharsets.UTF_8).toUriString());
        log.info("调用采集端: {}（带详情={}，读超时={}s）", uri, withDetail, readTimeoutOf(withDetail));
        try {
            return clientFor(withDetail).get()
                    .uri(uri)
                    .retrieve()
                    .body(BossSearchResponse.class);
        } catch (RestClientResponseException e) {
            // 采集端用状态码区分故障类型（409=风控、401=登录态失效、400=参数非法），
            // 这里翻译成人话再往上抛，否则前端只能看到一个裸的 500
            throw new IllegalStateException(describeCollectorError(e), e);
        }
    }

    /** 从信封里取 data；null 信封 / ok=false / data 为空都返回空列表（与旧 search 语义一致）。 */
    private List<BossJobItem> fromData(BossSearchResponse response) {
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

    /** 本页第一条带 {@code jd_error} 的岗位错误码；全成功时为 null（T158）。 */
    static String firstJdErrorOf(List<BossJobItem> items) {
        if (items == null) {
            return null;
        }
        for (BossJobItem item : items) {
            if (item != null && item.getJdError() != null && !item.getJdError().isBlank()) {
                return item.getJdError().trim();
            }
        }
        return null;
    }

    /** 带详情用长超时客户端，纯列表 / 单条详情继续用原来的 180s。 */
    private RestClient clientFor(boolean withDetail) {
        if (!withDetail) {
            return bossRestClient;
        }
        RestClient cached = detailBatchRestClient;
        if (cached == null) {
            synchronized (this) {
                cached = detailBatchRestClient;
                if (cached == null) {
                    org.springframework.http.client.SimpleClientHttpRequestFactory factory =
                            new org.springframework.http.client.SimpleClientHttpRequestFactory();
                    factory.setConnectTimeout(CONNECT_TIMEOUT_MS);
                    factory.setReadTimeout(Math.max(1, detailBatchReadTimeoutSeconds) * 1000);
                    cached = RestClient.builder().requestFactory(factory).build();
                    detailBatchRestClient = cached;
                }
            }
        }
        return cached;
    }

    /** 本次请求的读超时（秒），只用于日志 —— 让"为什么这次这么慢还没超时"有据可查。 */
    private int readTimeoutOf(boolean withDetail) {
        return withDetail ? Math.max(1, detailBatchReadTimeoutSeconds) : 180;
    }
}
