package com.smartrecruit.job.linkcheck;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 一份不可变的本体黑名单快照。
 *
 * <p><b>为什么做成不可变 + 整体替换</b>：检查请求可能并发（一个页面点两下），
 * 而刷新会替换整个集合。如果一边读一边改，就会出现"URL 表已经换了、host 表还没换"
 * 的半新半旧状态 —— 判定结果无法解释。所以刷新是<b>构造一个新快照再原子替换引用</b>，
 * 每个检查请求看到自始至终都是同一份数据。
 *
 * <p><b>三张表各自独立，是为了能回答"命中的是哪张表"</b>：
 * 一张大 Set 只能回答"命中了"，而工单要求输出 {@code matchedSource} 与
 * {@code matchedEntry} —— 所以分的不是存储而是解释能力。
 */
public final class BlocklistSnapshot {

    /** 文件名（刷新与加载共用，改这里就是改全链路）。 */
    public static final String FILE_URLHAUS_URLS = "urlhaus_urls.txt";
    public static final String FILE_URLHAUS_HOSTS = "urlhaus_hosts.txt";
    public static final String FILE_HOSTS = "stevenblack_hosts.txt";
    public static final String FILE_META = "meta.properties";

    /** meta.properties 的键。 */
    public static final String META_URLHAUS_FETCHED_AT = "urlhaus.fetchedAt";
    public static final String META_URLHAUS_FEED_UPDATED = "urlhaus.feedUpdated";
    public static final String META_URLHAUS_URL_COUNT = "urlhaus.urlCount";
    public static final String META_URLHAUS_HOST_COUNT = "urlhaus.hostCount";
    public static final String META_HOSTS_FETCHED_AT = "stevenblack.fetchedAt";
    public static final String META_HOSTS_COUNT = "stevenblack.hostCount";

    private final Set<String> urlhausUrls;
    private final Set<String> urlhausHosts;
    private final Set<String> blacklistHosts;
    private final Map<String, String> meta;
    private final boolean loaded;

    public BlocklistSnapshot(Set<String> urlhausUrls,
                             Set<String> urlhausHosts,
                             Set<String> blacklistHosts,
                             Map<String, String> meta,
                             boolean loaded) {
        this.urlhausUrls = urlhausUrls == null ? Set.of() : Collections.unmodifiableSet(urlhausUrls);
        this.urlhausHosts = urlhausHosts == null ? Set.of() : Collections.unmodifiableSet(urlhausHosts);
        this.blacklistHosts = blacklistHosts == null ? Set.of() : Collections.unmodifiableSet(blacklistHosts);
        this.meta = meta == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(meta));
        this.loaded = loaded;
    }

    /** 空快照：完全没有本地数据时的状态（不是"没有威胁"，是"没法比"）。 */
    public static BlocklistSnapshot empty() {
        return new BlocklistSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), false);
    }

    /** 是否加载到了任何可比对的数据。false ⇒ 任何"未命中"都不能读成"安全"。 */
    public boolean loaded() {
        return loaded;
    }

    /** 表①：URLhaus 完整恶意 URL 精确匹配。 */
    public boolean isMaliciousUrl(String url) {
        return url != null && urlhausUrls.contains(url);
    }

    /** 表①：URLhaus 恶意 host 精确匹配。 */
    public boolean isMaliciousHost(String host) {
        return host != null && urlhausHosts.contains(host);
    }

    /**
     * 表②：StevenBlack hosts 域名黑名单，<b>支持父域后缀匹配</b>。
     *
     * <p>为什么要往父域走：黑名单里登记的常常是裸域 {@code bad.example.com}，
     * 而实际链接是 {@code login.bad.example.com} —— 只做精确相等会漏。
     * 逐级上溯到只剩"顶级域"为止（到 {@code example.com} 就够，继续上溯到 {@code com}
     * 没有意义且会命中同名 TLD 噪声）。
     *
     * @return 命中的那一条黑名单条目；未命中返回 null
     */
    public String matchBlacklistHost(String host) {
        if (host == null || host.isEmpty()) {
            return null;
        }
        String h = host.toLowerCase(Locale.ROOT);
        while (true) {
            if (blacklistHosts.contains(h)) {
                return h;
            }
            int idx = h.indexOf('.');
            if (idx < 0) {
                return null;
            }
            String parent = h.substring(idx + 1);
            if (parent.indexOf('.') < 0) {
                // 只剩 "tld" 了，不再上溯（否则会拿 "com" 这种 TLD 去撞同名条目）
                return null;
            }
            h = parent;
        }
    }

    public int urlhausUrlCount() {
        return urlhausUrls.size();
    }

    public int urlhausHostCount() {
        return urlhausHosts.size();
    }

    public int blacklistHostCount() {
        return blacklistHosts.size();
    }

    public Map<String, String> meta() {
        return meta;
    }

    /** 数据集的"最近一次拿到新数据"的时间（取两源中较新的一个）。取不到返回 null。 */
    public LocalDateTime newestFetchedAt() {
        LocalDateTime a = parseMetaTime(meta.get(META_URLHAUS_FETCHED_AT));
        LocalDateTime b = parseMetaTime(meta.get(META_HOSTS_FETCHED_AT));
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.isAfter(b) ? a : b;
    }

    /** 数据集的"最旧的一份"的时间（取两源中较早的一个）—— 决定"过期"要看最旧的那份。 */
    public LocalDateTime oldestFetchedAt() {
        LocalDateTime a = parseMetaTime(meta.get(META_URLHAUS_FETCHED_AT));
        LocalDateTime b = parseMetaTime(meta.get(META_HOSTS_FETCHED_AT));
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.isBefore(b) ? a : b;
    }

    /**
     * 对外展示的"黑名单版本"文案。
     *
     * <p>URLhaus 的 feed 注解头里自带 {@code Last updated: ... (UTC)}，
     * 那是<b>数据本身的更新时间</b>，比"我们什么时候下载的"更有意义，所以优先用它。
     */
    public String versionText() {
        StringBuilder sb = new StringBuilder();
        String feed = meta.get(META_URLHAUS_FEED_UPDATED);
        if (feed != null && !feed.isBlank()) {
            sb.append("URLhaus ").append(feed);
        }
        LocalDateTime newest = newestFetchedAt();
        if (newest != null) {
            if (sb.length() > 0) {
                sb.append("；");
            }
            sb.append("本地缓存于 ").append(newest.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
        }
        if (sb.length() == 0) {
            // 没有任何本地数据时不能返回 null 让前端显示空白 ——
            // 空白会被读成"没有版本"（≈没事），而事实是"根本没比对过"。
            return "无本地黑名单（尚未加载）";
        }
        return sb.toString();
    }

    private static LocalDateTime parseMetaTime(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(v.trim());
        } catch (Exception e) {
            return null;
        }
    }
}
