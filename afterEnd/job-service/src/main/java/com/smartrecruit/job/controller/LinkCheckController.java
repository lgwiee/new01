package com.smartrecruit.job.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.job.linkcheck.BlocklistSnapshot;
import com.smartrecruit.job.linkcheck.BlocklistStore;
import com.smartrecruit.job.linkcheck.LinkCheckProperties;
import com.smartrecruit.job.linkcheck.LinkCheckResponse;
import com.smartrecruit.job.linkcheck.LinkCheckService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * T76 ③ 链接危险调查。
 *
 * <p><b>端点</b>（全部在 {@code /api/**} 保护面内，匿名调用是真 HTTP 401 —— T71 口径）：
 * <table border="1">
 *   <tr><th>方法</th><th>路径</th><th>权限</th><th>作用</th></tr>
 *   <tr><td>GET</td><td>/api/job/link-check?url=</td><td>登录</td>
 *       <td>检查一条链接。岗位详情页与「我的 → 链接安全检查」都调它。</td></tr>
 *   <tr><td>GET</td><td>/api/job/link-check/status</td><td>登录</td>
 *       <td>黑名单数据状况（版本/条数/是否过期）。供界面在检查前就能显示"数据有多新"。</td></tr>
 *   <tr><td>POST</td><td>/api/job/link-check/refresh</td><td><b>管理员</b></td>
 *       <td>手动刷新黑名单（会出网下载 feed）。见 SecurityConfig 里的声明。</td></tr>
 * </table>
 *
 * <p><b>为什么 GET 而不 POST</b>：检查是纯读取、无副作用、幂等，GET 语义吻合；
 * 而且演示时可以直接用浏览器或 curl 打开验证，不需要构造请求体。
 * （对比 T29 工商核验用 POST —— 那个真的会扣额度，这里不会。）
 *
 * <p>刷新用 POST 的理由不同：它<b>有副作用</b>（出网、写缓存文件），
 * 且 POST 天然不会被浏览器预取。
 */
@Slf4j
@RestController
@RequestMapping("/api/job")
@RequiredArgsConstructor
public class LinkCheckController {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final LinkCheckService linkCheckService;
    private final BlocklistStore blocklistStore;
    private final LinkCheckProperties linkCheckProperties;

    /** 检查一条链接。 */
    @GetMapping("/link-check")
    public Result<LinkCheckResponse> check(@RequestParam(name = "url", required = false) String url) {
        LinkCheckResponse resp = linkCheckService.check(url);
        // 故意只记 host 与结论，不把完整 URL 写进日志（避免日志里沉淀用户输入的这一类数据）
        log.info("T76 链接危险调查：host={} risk={} source={}",
                resp.getHost(), resp.getRiskLevel(), resp.getMatchedSource());
        return Result.success(resp);
    }

    /** 黑名单数据状况。 */
    @GetMapping("/link-check/status")
    public Result<Map<String, Object>> status() {
        BlocklistSnapshot snap = blocklistStore.snapshot();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", linkCheckProperties.isEnabled());
        out.put("cacheDir", linkCheckProperties.effectiveCacheDir());
        out.put("loaded", snap.loaded());
        out.put("blocklistVersion", snap.versionText());
        out.put("blocklistAgeHours", blocklistStore.ageHours(snap));
        out.put("dataStale", snap.loaded() && blocklistStore.isStale(snap));
        out.put("staleAfterHours", linkCheckProperties.effectiveStaleAfterHours());
        out.put("refreshIntervalHours", linkCheckProperties.getRefreshIntervalHours());
        out.put("lastRefreshAttemptAt", blocklistStore.lastRefreshAttemptAt() == null
                ? null : blocklistStore.lastRefreshAttemptAt().format(TS));
        out.put("lastRefreshError", blocklistStore.lastRefreshError());
        out.put("entries", Map.of(
                "urlhausUrls", snap.urlhausUrlCount(),
                "urlhausHosts", snap.urlhausHostCount(),
                "stevenblackHosts", snap.blacklistHostCount()));
        out.put("sources", snap.meta());

        Map<String, Object> sb = new LinkedHashMap<>();
        sb.put("enabled", linkCheckProperties.getSafeBrowsing().isEnabled());
        sb.put("configured", linkCheckProperties.getSafeBrowsing().usable());
        out.put("safeBrowsing", sb);
        return Result.success(out);
    }

    /** 手动刷新黑名单（管理员）。 */
    @PostMapping("/link-check/refresh")
    public Result<BlocklistStore.RefreshReport> refresh() {
        log.info("T76 链接危险调查：收到手动刷新请求");
        return Result.success(blocklistStore.refresh());
    }
}
