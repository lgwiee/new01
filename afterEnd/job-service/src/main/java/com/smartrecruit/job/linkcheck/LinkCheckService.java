package com.smartrecruit.job.linkcheck;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 链接危险调查的判定编排。
 *
 * <p><b>核心不变量：这个类里没有任何出网代码。</b>检查动作只读
 * {@link BlocklistStore#snapshot()} 和跑 {@link SelfRules} —— 所以
 * "绝不把用户 URL 外发给第三方"不是一句承诺，而是<b>这条链路上不存在那个代码路径</b>。
 * 唯一的例外是用户自己显式开启的可选路径 {@link SafeBrowsingClient}，
 * 它的返回体里会明确写着 {@code invoked=true}，让"URL 被发出去了"这件事对用户可见。
 *
 * <p><b>可解释性怎么落地</b>：{@code hits} 里每一条都带
 * {@code source}（哪张表）+ {@code entry}（命中条目原文）+ {@code detail}（为什么它可疑），
 * 用户能拿 {@code entry} 自己去搜。绝不出现"系统判断危险"这种无法复现的结论。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LinkCheckService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final BlocklistStore store;
    private final LinkCheckProperties properties;
    private final SafeBrowsingClient safeBrowsingClient;

    // ==================== 主入口 ====================

    public LinkCheckResponse check(String rawInput) {
        LinkCheckResponse resp = new LinkCheckResponse();
        resp.setInputUrl(rawInput);
        resp.setCheckedAt(LocalDateTime.now().format(TS));

        String input = rawInput == null ? "" : rawInput.trim();
        if (input.isEmpty()) {
            fillDataFreshness(resp);
            resp.setRiskLevel("unknown");
            resp.setRiskLabel("无法判定");
            resp.setMatchedSource("NONE");
            resp.setAdvice("没有拿到要检查的链接，请粘贴一条以 http:// 或 https:// 开头的网址。");
            return resp;
        }

        // 归一化：没写协议就补 https://（"粘贴任意 URL"的体验要求）
        String url = input;
        if (!url.contains("://")) {
            url = "https://" + url;
        }
        resp.setNormalizedUrl(url);

        Parsed parsed = Parsed.of(url);
        if (parsed == null) {
            fillDataFreshness(resp);
            resp.setRiskLevel("unknown");
            resp.setRiskLabel("无法判定");
            resp.setMatchedSource("NONE");
            resp.setAdvice("这条链接的格式无法解析（缺少可识别的域名）。请检查后重试，例如：https://www.example.com/page");
            resp.getNotes().add("解析失败，未做任何比对。");
            return resp;
        }
        resp.setHost(parsed.host());

        BlocklistSnapshot snap = store.snapshot();
        List<LinkCheckResponse.Hit> hits = new ArrayList<>();

        // ── 表① URLhaus：先精确 URL，再 host ────────────────────────
        String urlForMatch = parsed.url();
        if (snap.isMaliciousUrl(urlForMatch) || snap.isMaliciousUrl(stripTrailingSlash(urlForMatch))) {
            hits.add(new LinkCheckResponse.Hit("URLHAUS_URL", "malicious", urlForMatch,
                    "这条完整 URL 就在 URLhaus 恶意链接库里（该库收录的是正在分发恶意软件/钓鱼的链接）。"));
        }
        if (snap.isMaliciousHost(parsed.host())) {
            hits.add(new LinkCheckResponse.Hit("URLHAUS_HOST", "malicious", parsed.host(),
                    "该域名/主机在 URLhaus 恶意链接库里出现过，说明它被用于分发恶意样本。"));
        }

        // ── 表② StevenBlack hosts（支持父域后缀匹配）────────────────
        String blHit = snap.matchBlacklistHost(parsed.host());
        if (blHit != null) {
            hits.add(new LinkCheckResponse.Hit("STEVENBLACK", "suspicious", blHit,
                    "命中的是 StevenBlack hosts 汇总表里的域名 " + blHit + "。"
                            + "该表是广告、追踪与恶意域名的混合名单，所以这里判「可疑」而不是「恶意」，需要你自己判断。"));
        }

        // ── 表③ 自建规则 ────────────────────────────────────────────
        for (SelfRules.Hit h : SelfRules.evaluate(parsed.scheme(), parsed.host(), parsed.port(),
                parsed.userInfo(), parsed.url())) {
            hits.add(new LinkCheckResponse.Hit("SELF_RULE", "suspicious", h.entry(),
                    "[" + h.rule() + "] " + h.detail()));
        }

        resp.setHits(hits);

        // ── 汇总 ───────────────────────────────────────────────────
        String level = aggregateLevel(hits, snap.loaded());
        resp.setRiskLevel(level);
        resp.setRiskLabel(labelOf(level));

        Optional<LinkCheckResponse.Hit> primary = primaryHit(hits);
        if (primary.isPresent()) {
            resp.setMatchedSource(primary.get().getSource());
            resp.setMatchedEntry(primary.get().getEntry());
            resp.setMatchedDetail(primary.get().getDetail());
        } else {
            resp.setMatchedSource("NONE");
        }

        fillDataFreshness(resp);
        resp.setAdvice(buildAdvice(level, hits, resp));

        // 可选路径：默认不调用（见 SafeBrowsingClient 类注释）
        resp.setSafeBrowsing(safeBrowsingClient.check(parsed.url()));

        return resp;
    }

    // ==================== 汇总口径 ====================

    /**
     * 把多条命中收敛成一个等级。
     *
     * <p>规则：有 {@code malicious} 就是 malicious；否则有 {@code suspicious} 就是 suspicious；
     * 都没有时 —— <b>只有当黑名单真的加载了</b>才算 {@code safe}，
     * 否则是 {@code unknown}（"没比对过"不是"安全"）。
     */
    private String aggregateLevel(List<LinkCheckResponse.Hit> hits, boolean blocklistLoaded) {
        if (hits.stream().anyMatch(h -> "malicious".equals(h.getLevel()))) {
            return "malicious";
        }
        if (hits.stream().anyMatch(h -> "suspicious".equals(h.getLevel()))) {
            return "suspicious";
        }
        return blocklistLoaded ? "safe" : "unknown";
    }

    private Optional<LinkCheckResponse.Hit> primaryHit(List<LinkCheckResponse.Hit> hits) {
        // 优先级：URLhaus URL > URLhaus host > StevenBlack > 自建规则
        List<String> order = List.of("URLHAUS_URL", "URLHAUS_HOST", "STEVENBLACK", "SELF_RULE");
        for (String src : order) {
            for (LinkCheckResponse.Hit h : hits) {
                if (src.equals(h.getSource())) {
                    return Optional.of(h);
                }
            }
        }
        return Optional.empty();
    }

    private String labelOf(String level) {
        return switch (level) {
            case "malicious" -> "危险";
            case "suspicious" -> "可疑";
            case "safe" -> "本次未命中";
            default -> "无法判定";
        };
    }

    /**
     * 建议文案。
     *
     * <p><b>工单点名要区分两种情况，这里各有一支</b>：
     * ① 本次未命中任何黑名单（{@code safe}）—— 要主动说清"未命中 ≠ 绝对安全"；
     * ② 黑名单数据过期（{@code dataStale}）—— 要在同一句话里把这个限定说出来，
     * 否则用户会把"没查到"当成"查过且安全"。
     * 另外 {@code unknown}（本地数据根本没加载）必须与 {@code safe} 用完全不同的文案。
     */
    private String buildAdvice(String level, List<LinkCheckResponse.Hit> hits, LinkCheckResponse resp) {
        BlocklistSnapshot snap = store.snapshot();
        StringBuilder sb = new StringBuilder();

        switch (level) {
            case "malicious" -> sb.append("这条链接命中了恶意链接库（URLhaus），强烈建议不要访问；"
                    + "如果已经打开过，请不要下载文件、不要输入任何账号或支付信息。");
            case "suspicious" -> {
                boolean fromBlacklist = hits.stream().anyMatch(h -> "STEVENBLACK".equals(h.getSource()));
                if (fromBlacklist) {
                    sb.append("该域名在公开的广告/恶意域名汇总名单中。这份名单混合了广告追踪与恶意域名，"
                            + "命中不等于对方一定是骗子，但建议先确认这个域名确实是该公司的官方网站再访问。");
                } else {
                    sb.append("没有命中黑名单，但链接的形态存在可疑特征（见上方\"凭什么这么说\"）。"
                            + "建议先核对域名是不是对方官方网站，再决定要不要访问。");
                }
            }
            case "safe" -> sb.append("本次已与本地黑名单比对，未命中任何条目（黑名单共 ")
                    .append(snap.urlhausUrlCount() + snap.urlhausHostCount() + snap.blacklistHostCount())
                    .append(" 条）。未命中不等于绝对安全 —— 黑名单只能覆盖已被收录的恶意链接，"
                            + "新注册的钓鱼站不可能在里面。");
            default -> sb.append("本次没有做黑名单比对（本地黑名单数据尚未加载），"
                    + "只跑了自建形态规则。这个结论不能读作「安全」。");
        }

        if (Boolean.TRUE.equals(resp.getDataStale())) {
            sb.append(" 注意：本地黑名单数据已过期（").append(resp.getBlocklistAgeHours() == null ? "?" : resp.getBlocklistAgeHours())
                    .append(" 小时前更新，超过 ").append(properties.effectiveStaleAfterHours())
                    .append(" 小时阈值），本次比对可能漏掉最近新出现的恶意链接。");
        }
        sb.append(" 本次调查是本地比对，你的链接没有被发送给任何第三方站点。");
        return sb.toString();
    }

    /** 填数据新鲜度相关字段（每次检查都要如实给出，与是否命中无关）。 */
    private void fillDataFreshness(LinkCheckResponse resp) {
        BlocklistSnapshot snap = store.snapshot();
        resp.setBlocklistAvailable(snap.loaded());
        resp.setBlocklistVersion(snap.versionText());
        Long age = store.ageHours(snap);
        resp.setBlocklistAgeHours(age);
        resp.setDataStale(snap.loaded() && store.isStale(snap));

        Map<String, LinkCheckResponse.SourceInfo> sources = new LinkedHashMap<>();
        LinkCheckResponse.SourceInfo uh = new LinkCheckResponse.SourceInfo();
        uh.setFetchedAt(snap.meta().get(BlocklistSnapshot.META_URLHAUS_FETCHED_AT));
        uh.setFeedUpdated(snap.meta().get(BlocklistSnapshot.META_URLHAUS_FEED_UPDATED));
        uh.setCount(snap.urlhausUrlCount());
        sources.put("URLhaus(恶意URL/host)", uh);

        LinkCheckResponse.SourceInfo sb = new LinkCheckResponse.SourceInfo();
        sb.setFetchedAt(snap.meta().get(BlocklistSnapshot.META_HOSTS_FETCHED_AT));
        sb.setCount(snap.blacklistHostCount());
        sources.put("StevenBlack(广告/恶意域名)", sb);
        resp.setBlocklistSources(sources);

        if (!snap.loaded()) {
            resp.getNotes().add("本地黑名单未加载：本次只跑了自建形态规则，未做任何黑名单比对。");
        } else if (Boolean.TRUE.equals(resp.getDataStale())) {
            resp.getNotes().add("本地黑名单数据已过期，比对结果可能滞后于最新威胁情报。");
        }
        if (!properties.isEnabled()) {
            resp.getNotes().add("link-check.enabled=false：本服务只跑自建规则。");
        }
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    /** 归一化后的 URL 组成。 */
    public record Parsed(String url, String scheme, String host, int port, boolean userInfo) {

        /** 解析失败返回 null（不抛异常 —— 用户输入什么都有可能）。 */
        public static Parsed of(String url) {
            String scheme = null;
            String host = null;
            int port = -1;
            boolean userInfo = false;

            try {
                URI u = URI.create(url);
                scheme = u.getScheme() == null ? null : u.getScheme().toLowerCase(Locale.ROOT);
                host = u.getHost();
                port = u.getPort();
                userInfo = u.getUserInfo() != null && !u.getUserInfo().isBlank();
            } catch (Exception ignored) {
                // 落到手写解析
            }

            if (host == null || host.isEmpty()) {
                // 手写兜底：形如 http://user@host:port/path
                String s = url;
                int schemeIdx = s.indexOf("://");
                if (schemeIdx >= 0) {
                    scheme = s.substring(0, schemeIdx).toLowerCase(Locale.ROOT);
                    s = s.substring(schemeIdx + 3);
                }
                int slash = s.indexOf('/');
                if (slash >= 0) {
                    s = s.substring(0, slash);
                }
                int q = s.indexOf('?');
                if (q >= 0) {
                    s = s.substring(0, q);
                }
                int hash = s.indexOf('#');
                if (hash >= 0) {
                    s = s.substring(0, hash);
                }
                int at = s.indexOf('@');
                if (at >= 0) {
                    userInfo = true;
                    s = s.substring(at + 1);
                }
                // IPv6 字面量 [::1]:8080
                if (s.startsWith("[")) {
                    int close = s.indexOf(']');
                    if (close > 0) {
                        host = s.substring(1, close);
                        if (s.length() > close + 1 && s.charAt(close + 1) == ':') {
                            port = parseIntSafe(s.substring(close + 2));
                        }
                    }
                } else {
                    int colon = s.indexOf(':');
                    if (colon >= 0) {
                        port = parseIntSafe(s.substring(colon + 1));
                        s = s.substring(0, colon);
                    }
                    host = s;
                }
            }

            if (host == null || host.isBlank()) {
                return null;
            }
            host = host.toLowerCase(Locale.ROOT);
            return new Parsed(url, scheme == null ? "http" : scheme, host, port, userInfo);
        }

        private static int parseIntSafe(String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (Exception e) {
                return -1;
            }
        }
    }
}
