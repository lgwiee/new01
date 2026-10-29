package com.smartrecruit.job.platform;

import com.smartrecruit.job.client.BossApiClient;
import com.smartrecruit.job.dto.BossJobItem;
import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.platform.collector.BossPlatformScraper;
import com.smartrecruit.job.platform.collector.LiepinPlatformScraper;
import com.smartrecruit.job.platform.collector.ZhilianPlatformScraper;
import com.smartrecruit.job.service.impl.DetailPacer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T151 验收①②：<b>等价性</b> —— 迁移前后"同一组参数跑 search"逐条相同。
 *
 * <h3>为什么不是跨构建的 before/after，而是同一次运行内的双路对比</h3>
 * 工单要求"阶段 A/B 前后，同一组参数跑 search，比对 id 集合 + 条数 + 每条关键字段"。
 * 真按"两次构建、两次启动"做，会比出<b>环境差异</b>（DB 被别的采集改过、采集端缓存不同、
 * 时钟跨页），却比不出代码差异 —— 那种差异在本单里根本不存在，因为搜索的底层实现没换。
 *
 * <p>所以这里用更强的做法：<b>同一个进程、同一份固定响应、同一组参数</b>，
 * 分别走"改造前的调用点"（{@code bossApiClient.searchWithPageGuard(req, platform)}）
 * 与"改造后的调用点"（{@code registry.require(platform).search(cmd)}），然后比对
 * <ol>
 *   <li><b>HTTP 请求序列逐字节相同</b>（URL、参数、顺序、页数）——
 *       这是最强的等价性断言：连"多发一次请求"都逃不掉；</li>
 *   <li><b>返回条数与 id 序列相同</b>；</li>
 *   <li><b>每一条的每一个字段相同</b>（反射逐个字段比对，不挑字段）。</li>
 * </ol>
 *
 * <h3>零成本 / 零外部依赖</h3>
 * 假采集端是 JDK 自带的 {@link HttpServer}，绑定 127.0.0.1 的<b>随机端口</b>，
 * 按页返回固定 JSON。它<b>不连</b>真实采集端（:8000）、不消耗 BOSS 额度、
 * 不需要启动或重启任何服务，{@code mvn test} 里可重复跑任意次。
 *
 * <h3>6 组参数</h3>
 * 三个平台 × 两种条件（带城市 / 不带城市）。
 * 这是工单要求的下限，也是三条真实调用路径的最小覆盖：
 * BOSS（默认平台）、猎聘（直取详情那类）、智联（检索自带正文那类）。
 */
class PlatformScraperEquivalenceT151Test {

    /** 假采集端：固定两页数据（15 条满页 + 7 条不足一页），并记录收到的每一个请求。 */
    private static HttpServer server;
    private static String baseUrl;
    private static final List<String> REQUEST_LOG = new ArrayList<>();

    private static BossApiClient client;
    private static PlatformScraperRegistry registry;

    @BeforeAll
    static void startFakeCollector() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/jobs/search", PlatformScraperEquivalenceT151Test::handleSearch);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        client = new BossApiClient(RestClient.builder().build());
        ReflectionTestUtils.setField(client, "baseUrl", baseUrl);

        DetailPacer pacer = new DetailPacer();
        registry = new PlatformScraperRegistry(List.of(
                new BossPlatformScraper(client, pacer),
                new LiepinPlatformScraper(client, pacer),
                new ZhilianPlatformScraper(client)));
    }

    @AfterAll
    static void stopFakeCollector() {
        if (server != null) {
            server.stop(0);
        }
    }

    // ==================== 用例 ====================

    @Test
    @DisplayName("E1 六组参数（三平台 × 有无城市）：HTTP 请求序列 + 条数 + id + 全字段逐条相同")
    void allSixCombinationsAreEquivalent() {
        for (String platform : List.of(Platforms.BOSS, Platforms.LIEPIN, Platforms.ZHILIAN)) {
            for (boolean withCity : new boolean[]{true, false}) {
                assertEquivalent(platform, withCity);
            }
        }
    }

    @Test
    @DisplayName("E2 老公开方法（只要列表）与新的带元信息方法：items 完全相同")
    void legacyListMethodStillMatchesMetaMethod() {
        IngestRequest request = requestOf(Platforms.BOSS, true);
        List<BossJobItem> legacy = client.searchWithPageGuard(request, Platforms.BOSS);
        BossApiClient.PageGuardedSearch meta = client.searchWithPageGuardMeta(request, Platforms.BOSS);

        assertEquals(legacy.size(), meta.items().size(), "条数必须一致");
        for (int i = 0; i < legacy.size(); i++) {
            assertSameAllFields(legacy.get(i), meta.items().get(i));
        }
        // T148 守卫的判定也要一致：第 2 页只有 7 条 < 15 ⇒ 不足一页即终止。
        assertEquals(2, meta.pagesFetched(), "应当只发了 2 页（第 2 页不足一页即终止）");
        assertEquals(SearchResult.StopReason.SHORT_PAGE, meta.stopReason());
        assertFalse(meta.hasMore(), "平台侧已经到底");
    }

    @Test
    @DisplayName("E3 平台归属不串台：每组的 sourceUrl 都带自己的平台 key")
    void itemsDoNotCrossOverBetweenPlatforms() {
        for (String platform : List.of(Platforms.BOSS, Platforms.LIEPIN, Platforms.ZHILIAN)) {
            SearchResult result = registry.require(platform).search(SearchCommand.from(requestOf(platform, true)));
            assertTrue(result.size() > 0, platform + " 应当拿到数据");
            for (PlatformJobItem item : result.getItems()) {
                assertTrue(item.getSourceUrl().contains("/" + platform + "/"),
                        platform + " 拿到了别的平台的数据：" + item.getSourceUrl());
            }
        }
    }

    // ==================== 核心比对 ====================

    private void assertEquivalent(String platform, boolean withCity) {
        IngestRequest request = requestOf(platform, withCity);

        // ---- 改造前的调用点：JobIngestServiceImpl 原来就那么调的 ----
        REQUEST_LOG.clear();
        List<BossJobItem> before = client.searchWithPageGuard(request, platform);
        List<String> beforeRequests = new ArrayList<>(REQUEST_LOG);

        // ---- 改造后的调用点：注册表取适配器 ----
        REQUEST_LOG.clear();
        PlatformScraper scraper = registry.require(platform);
        SearchResult after = scraper.search(SearchCommand.from(request));
        List<String> afterRequests = new ArrayList<>(REQUEST_LOG);

        String label = platform + (withCity ? "/带城市" : "/无城市");

        // ① HTTP 请求序列：连"多发一次请求"都不允许
        assertEquals(beforeRequests, afterRequests, label + " 的 HTTP 请求序列不一致");
        assertTrue(beforeRequests.size() >= 2, label + " 应当至少发了 2 页，实际 " + beforeRequests.size());

        // ② 条数与 id 序列
        assertEquals(before.size(), after.size(), label + " 的条数不一致");
        assertEquals(idsOf(before), idsOfItems(after.getItems()), label + " 的 id 序列不一致");

        // ③ 每一条的每一个字段
        for (int i = 0; i < before.size(); i++) {
            assertSameAllFields(before.get(i), after.getItems().get(i).toBossJobItem());
        }

        // 把实测数字打到构建日志里：报告里的"6 组、每组几页、几条第几条"全部来自这一行，
        // 不接受"跑过了"式自述。
        System.out.printf("[T151等价性] %-16s 请求 %d 页 / 返回 %d 条 / 首条请求 %s / 停止原因 %s / 还有更多 %s%n",
                label, beforeRequests.size(), before.size(), beforeRequests.get(0),
                after.getStopReason(), after.isHasMore());
    }

    private static List<String> idsOf(List<BossJobItem> items) {
        List<String> ids = new ArrayList<>(items.size());
        for (BossJobItem item : items) {
            ids.add(item.getSourceUrl());
        }
        return ids;
    }

    private static List<String> idsOfItems(List<PlatformJobItem> items) {
        List<String> ids = new ArrayList<>(items.size());
        for (PlatformJobItem item : items) {
            ids.add(item.getSourceUrl());
        }
        return ids;
    }

    /**
     * 反射逐个字段比对两个 {@link BossJobItem}。
     *
     * <p>为什么不挑几个"关键字段"比：挑字段等于把"哪些字段重要"钉在测试里，
     * 而本单的风险恰恰是<b>漏掉一个不起眼的字段</b>（比如 {@code greeted}、
     * {@code boss_active} 这种）。反射比全部字段，将来加了字段也自动覆盖。
     */
    private static void assertSameAllFields(BossJobItem expected, BossJobItem actual) {
        assertNotNull(expected);
        assertNotNull(actual);
        for (Field field : BossJobItem.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            field.setAccessible(true);
            try {
                assertEquals(field.get(expected), field.get(actual),
                        "字段 " + field.getName() + " 不一致（这正是「迁移丢字段」的样子）");
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    // ==================== 固定数据 ====================

    private static IngestRequest requestOf(String platform, boolean withCity) {
        IngestRequest request = new IngestRequest();
        request.setQuery("Java开发");
        request.setCity(withCity ? "长沙" : null);
        request.setPlatform(platform);
        // 3 页上限 + 40 条目标：假采集端只给 15+7，第 2 页不足一页即终止 ⇒ 实际 2 页。
        request.setPages(3);
        request.setCount(40);
        return request;
    }

    private static void handleSearch(HttpExchange exchange) throws IOException {
        String uri = exchange.getRequestURI().toString();
        REQUEST_LOG.add(uri);

        Map<String, String> params = parseQuery(exchange.getRequestURI().getRawQuery());
        int page = Integer.parseInt(params.getOrDefault("page", "1"));
        // 从 platform 参数里取平台名（假数据的 source_url 要带它，E3 用它查串台）
        String platform = params.getOrDefault("platform", Platforms.BOSS);

        int size = page == 1 ? 15 : page == 2 ? 7 : 0;
        boolean hasMore = page < 2;

        StringBuilder data = new StringBuilder("[");
        for (int i = 0; i < size; i++) {
            if (i > 0) {
                data.append(',');
            }
            int seq = (page - 1) * 15 + i + 1;
            data.append(item(platform, seq));
        }
        data.append(']');

        String body = "{\"ok\":true,"
                + "\"data\":" + data + ","
                + "\"pagination\":{\"page\":" + page + ",\"has_more\":" + hasMore + "}}";

        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** 一条字段"填满"的岗位 —— 空字段测不出丢字段。 */
    private static String item(String platform, int seq) {
        return "{"
                + "\"job_id\":\"" + platform + "-" + seq + "\","
                + "\"title\":\"Java开发工程师" + seq + "\","
                + "\"company\":\"测试公司" + seq + "\","
                + "\"salary\":\"" + (10 + seq) + "-" + (15 + seq) + "K\","
                + "\"city\":\"长沙\","
                + "\"district\":\"岳麓区\","
                + "\"experience\":\"3-5年\","
                + "\"education\":\"本科\","
                + "\"skills\":[\"Java\",\"Spring Boot\"],"
                + "\"welfare\":[\"五险一金\",\"年终奖\"],"
                + "\"industry\":\"互联网\","
                + "\"scale\":\"100-499人\","
                + "\"stage\":\"C轮\","
                + "\"boss_name\":\"张先生\","
                + "\"boss_title\":\"技术总监\","
                + "\"boss_active\":\"今日活跃\","
                + "\"security_id\":\"sec-" + platform + "-" + seq + "\","
                + "\"greeted\":false,"
                + "\"source\":\"" + platform + "\","
                + "\"source_url\":\"https://example." + platform + ".com/" + platform + "/" + seq + ".html\","
                + "\"raw_text\":\"{\\\"jd\\\":\\\"列表原始 JSON\\\"}\","
                + "\"description\":\"岗位职责：负责采集链路与清洗规则；任职要求：熟悉 Java 与 MySQL，"
                + "有微服务经验者优先，能独立排查线上问题，具备良好的沟通与协作能力。\""
                + "}";
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            int idx = pair.indexOf('=');
            if (idx <= 0) {
                continue;
            }
            String key = pair.substring(0, idx);
            String value = pair.substring(idx + 1);
            params.put(key, java.net.URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return params;
    }
}
