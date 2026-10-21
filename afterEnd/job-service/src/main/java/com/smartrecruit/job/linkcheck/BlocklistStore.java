package com.smartrecruit.job.linkcheck;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 本地黑名单的加载 / 刷新 / 缓存。
 *
 * <p><b>它解决什么问题</b>：T74 §4 的结论是走"本地黑名单比对"而不是按次计费的查询 API。
 * 那么就必须有人把两份公开 feed（URLhaus + StevenBlack hosts）拉下来、归一化成
 * 本地文件、并在<b>检查时不出网</b>。
 *
 * <p><b>出网只发生在刷新时</b>：{@link #refresh()} 会去下载 feed；
 * 而 {@link LinkCheckService} 的检查动作<b>一次网络请求都不发</b> ——
 * 这是"绝不把用户 URL 外发给任何第三方"这条硬要求的实现方式：
 * 不是"我们承诺不外发"，而是"这条链路上根本没有出网点"。
 *
 * <p><b>离线降级</b>：刷新失败时<b>不抛异常、不清空数据</b>，
 * 直接沿用上一次的缓存快照，并把 {@code fetchedAt} 原样保留 ——
 * 于是检查结果里的 {@code blocklistVersion} 会诚实地显示"这份数据是什么时候的"。
 * 如果连缓存都没有（全新机器 + 断网），快照为 {@link BlocklistSnapshot#empty()}，
 * {@code loaded()=false}，检查端必须据此拒绝回答"安全"。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BlocklistStore {

    private static final DateTimeFormatter FETCH_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final LinkCheckProperties properties;

    private volatile BlocklistSnapshot snapshot = BlocklistSnapshot.empty();

    /** 定时刷新用。刻意不用 Spring 的 @Scheduled（见 Properties 注释）。 */
    private ScheduledExecutorService scheduler;

    /** HTTP 客户端：只在构造后创建一次（每次刷新复用，避免反复建连接工厂）。 */
    private volatile RestClient http;

    private volatile LocalDateTime lastRefreshAttemptAt;
    private volatile String lastRefreshError;

    // ==================== 生命周期 ====================

    @PostConstruct
    void init() {
        loadFromCache();
        if (!properties.isEnabled()) {
            log.info("T76 链接危险调查：link-check.enabled=false，仅保留自建规则与本地缓存");
            return;
        }
        if (properties.isRefreshOnStartupIfMissing()
                && (!snapshot.loaded() || isStale(snapshot))) {
            // 异步：不拖慢启动，也不让"首次部署要先手敲一条刷新命令"这种事发生。
            Thread t = new Thread(() -> {
                try {
                    refresh();
                } catch (Exception e) {
                    log.warn("启动时自动刷新黑名单失败（不影响启动，继续用缓存）：{}", e.getMessage());
                }
            }, "linkcheck-boot-refresh");
            t.setDaemon(true);
            t.start();
        }
        startScheduler();
    }

    @PreDestroy
    void shutdown() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }

    private void startScheduler() {
        int hours = properties.getRefreshIntervalHours();
        if (hours <= 0) {
            log.info("T76 链接危险调查：未启用定时刷新（refresh-interval-hours={}），只保留手动刷新入口", hours);
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "linkcheck-refresh");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                refresh();
            } catch (Exception e) {
                log.warn("定时刷新黑名单失败（继续用缓存）：{}", e.getMessage());
            }
        }, hours, hours, TimeUnit.HOURS);
        log.info("T76 链接危险调查：已启用定时刷新，每 {} 小时一次", hours);
    }

    // ==================== 读 ====================

    public BlocklistSnapshot snapshot() {
        return snapshot;
    }

    /** 数据是否已过期（按"最旧的一份"算 —— 两份 feed 里有一份旧了就该提示）。 */
    public boolean isStale(BlocklistSnapshot s) {
        LocalDateTime oldest = s.oldestFetchedAt();
        if (oldest == null) {
            return true;
        }
        long hours = Duration.between(oldest, LocalDateTime.now()).toHours();
        return hours > properties.effectiveStaleAfterHours();
    }

    /** 数据距今多少小时。取不到返回 null。 */
    public Long ageHours(BlocklistSnapshot s) {
        LocalDateTime oldest = s.oldestFetchedAt();
        if (oldest == null) {
            return null;
        }
        return Duration.between(oldest, LocalDateTime.now()).toHours();
    }

    public LocalDateTime lastRefreshAttemptAt() {
        return lastRefreshAttemptAt;
    }

    public String lastRefreshError() {
        return lastRefreshError;
    }

    // ==================== 加载缓存 ====================

    /** 从本地缓存文件读取。文件不存在 ⇒ 保持空快照（不抛异常）。 */
    public void loadFromCache() {
        Path dir = cacheDir();
        Set<String> uhUrls = readLines(dir.resolve(BlocklistSnapshot.FILE_URLHAUS_URLS));
        Set<String> uhHosts = readLines(dir.resolve(BlocklistSnapshot.FILE_URLHAUS_HOSTS));
        Set<String> hosts = readLines(dir.resolve(BlocklistSnapshot.FILE_HOSTS));
        Map<String, String> meta = readMeta(dir.resolve(BlocklistSnapshot.FILE_META));

        boolean loaded = !uhUrls.isEmpty() || !uhHosts.isEmpty() || !hosts.isEmpty();
        snapshot = new BlocklistSnapshot(uhUrls, uhHosts, hosts, meta, loaded);
        if (loaded) {
            log.info("T76 链接危险调查：已从本地缓存加载黑名单 —— URLhaus url={} host={} / hosts域名={}，版本={}",
                    uhUrls.size(), uhHosts.size(), hosts.size(), snapshot.versionText());
        } else {
            log.warn("T76 链接危险调查：本地缓存为空（{}）。检查接口仍可用，但会明确返回\"黑名单未加载\"，"
                    + "绝不会把\"没查到\"说成\"安全\"。请调用刷新入口或运行 refresh-blocklist.sh。", dir);
        }
    }

    private Set<String> readLines(Path p) {
        Set<String> out = new HashSet<>();
        if (!Files.isRegularFile(p)) {
            return out;
        }
        try {
            for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                String s = line.trim();
                if (s.isEmpty() || s.startsWith("#")) {
                    continue;
                }
                out.add(s);
            }
        } catch (IOException e) {
            log.warn("读取黑名单缓存失败 {}：{}", p, e.getMessage());
        }
        return out;
    }

    private Map<String, String> readMeta(Path p) {
        Map<String, String> out = new LinkedHashMap<>();
        if (!Files.isRegularFile(p)) {
            return out;
        }
        try {
            for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                String s = line.trim();
                if (s.isEmpty() || s.startsWith("#")) {
                    continue;
                }
                int i = s.indexOf('=');
                if (i <= 0) {
                    continue;
                }
                out.put(s.substring(0, i).trim(), s.substring(i + 1).trim());
            }
        } catch (IOException e) {
            log.warn("读取黑名单元数据失败 {}：{}", p, e.getMessage());
        }
        return out;
    }

    // ==================== 刷新 ====================

    /**
     * 从网络刷新两份 feed。**任何失败都不抛异常**（离线降级由调用方按返回值判断）。
     */
    public synchronized RefreshReport refresh() {
        lastRefreshAttemptAt = LocalDateTime.now();
        RefreshReport report = new RefreshReport();
        report.setStartedAt(lastRefreshAttemptAt);

        if (!properties.isEnabled()) {
            lastRefreshError = "link-check.enabled=false，已跳过刷新";
            report.setOk(false);
            report.setError(lastRefreshError);
            report.setUsedCacheFallback(true);
            report.setBlocklistVersion(snapshot.versionText());
            return report;
        }

        Path dir = cacheDir();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            lastRefreshError = "无法创建缓存目录 " + dir + "：" + e.getMessage();
            log.warn(lastRefreshError);
            report.setOk(false);
            report.setError(lastRefreshError);
            report.setUsedCacheFallback(true);
            report.setBlocklistVersion(snapshot.versionText());
            return report;
        }

        Set<String> uhUrls = new HashSet<>();
        Set<String> uhHosts = new HashSet<>();
        Map<String, String> newMeta = new LinkedHashMap<>();

        // ── 源① URLhaus ──────────────────────────────────────────────
        boolean urlhausOk = false;
        try {
            // 官方源用短超时（5s 连接 / 20s 读）：不可达时立刻回退镜像，别卡住刷新
            String body = httpGet(properties.getUrlhausUrl(), 5_000, 20_000);
            String feedUpdated = null;
            List<String> lines = body.lines().toList();
            for (String line : lines) {
                String s = line.trim();
                if (s.startsWith("#")) {
                    int k = s.indexOf("Last updated:");
                    if (k >= 0) {
                        // 注解行形如： "# Last updated: 2026-10-12 03:22:18 (UTC)                      #"
                        // 尾部还有一层 '#' 与大量空白（那是 ASCII 边框），必须剥掉，
                        // 否则"版本号"里会带一串空格和井号（实测踩过）。
                        feedUpdated = stripBannerTail(s.substring(k + "Last updated:".length()));
                    }
                    continue;
                }
                if (s.isEmpty()) {
                    continue;
                }
                List<String> cols = splitCsv(s);
                if (cols.size() < 3) {
                    continue;
                }
                String url = cols.get(2).trim();
                if (url.isEmpty() || !url.contains("://")) {
                    continue;
                }
                // ★ 只按**原样**存，不做大小写变体。
                //
                //   一开始这里额外塞了一份 url.toLowerCase() 变体（想容忍大小写漂移），
                //   结果是条数从"feed 实际行数"膨胀成 feed行数 + 含大写行数（实测 32817 → 46215），
                //   让 urlCount 这个对外展示的数字变成不可信的数 —— 而且和运维脚本
                //   refresh-blocklist.sh 的口径对不上（那个是 sort -u 原样存）。
                //   两个实现口径不一致本身就是 bug，所以这里统一为"原样存、精确匹配"。
                //
                //   主机那一层仍然是不区分大小写的（hosts 单独成表），
                //   所以用户粘贴时就算把域名写成大写，URLHAUS_HOST 那一档照样能命中。
                uhUrls.add(url);
                String host = hostOf(url);
                if (host != null && !host.isEmpty()) {
                    uhHosts.add(host);
                }
            }
            urlhausOk = true;
            newMeta.put(BlocklistSnapshot.META_URLHAUS_FETCHED_AT, LocalDateTime.now().format(FETCH_TS));
            if (feedUpdated != null) {
                newMeta.put(BlocklistSnapshot.META_URLHAUS_FEED_UPDATED, feedUpdated);
            }
            newMeta.put(BlocklistSnapshot.META_URLHAUS_URL_COUNT, String.valueOf(uhUrls.size()));
            newMeta.put(BlocklistSnapshot.META_URLHAUS_HOST_COUNT, String.valueOf(uhHosts.size()));
            report.getSources().put("URLhaus", "ok entries=" + uhUrls.size() + " url, " + uhHosts.size() + " host");
        } catch (Exception e) {
            // ── 源① fallback（2026-10-21）：官方 urlhaus.abuse.ch 在本机网络不可达（connect timeout），
            //    导致黑名单永远停在旧缓存、界面一直"已过期"。改用 jsDelivr 镜像的 URLhaus 派生表
            //    （curbengh/urlhaus-filter，GitHub 上 malware-filter 的镜像）。
            //    代价：镜像只有**域名**、没有逐条 URL ⇒ uhUrls 为空，但 host 级命中照常工作。
            //    镜像也挂时保持原行为（用缓存 + 如实报错），绝不假装成功。
            boolean mirrorOk = false;
            try {
                String body = httpGet(properties.getUrlhausMirrorUrl());
                int n = 0;
                for (String line : body.lines().toList()) {
                    String s = line.trim();
                    if (s.isEmpty() || s.startsWith("#") || s.startsWith("!")) {
                        continue;
                    }
                    String domain = s.toLowerCase(Locale.ROOT);
                    if (!HOSTNAME.matcher(domain).matches()) {
                        continue;
                    }
                    if (uhHosts.add(domain)) {
                        n++;
                    }
                }
                if (n > 0) {
                    mirrorOk = true;
                    // 关键：镜像成功也要把 urlhausOk 置真，否则 479 行会判成"部分失败"⇒
                    // usedCacheFallback=true、旧文件被沿用，界面上看到的仍是旧条数（实测踩到）。
                    urlhausOk = true;
                    newMeta.put(BlocklistSnapshot.META_URLHAUS_FETCHED_AT, LocalDateTime.now().format(FETCH_TS));
                    newMeta.put(BlocklistSnapshot.META_URLHAUS_FEED_UPDATED,
                            "mirror-" + LocalDateTime.now().toLocalDate().toString());
                    newMeta.put(BlocklistSnapshot.META_URLHAUS_URL_COUNT, "0");
                    newMeta.put(BlocklistSnapshot.META_URLHAUS_HOST_COUNT, String.valueOf(uhHosts.size()));
                    report.getSources().put("URLhaus",
                            "ok(mirror jsDelivr) host=" + n + " ｜ 官方源失败：" + e.getClass().getSimpleName());
                    log.info("URLhaus 官方源失败，镜像可用：host={}", n);
                }
            } catch (Exception me) {
                log.warn("URLhaus 镜像也失败：{}", me.getMessage());
            }
            if (!mirrorOk) {
                report.getSources().put("URLhaus", "FAILED " + e.getClass().getSimpleName() + ": " + e.getMessage());
                log.warn("刷新 URLhaus 失败（官方与镜像都不可用）：{}", e.getMessage());
            }
        }

        // ── 源② StevenBlack hosts ────────────────────────────────────
        Set<String> hosts = new HashSet<>();
        boolean hostsOk = false;
        try {
            String body = httpGet(properties.getHostsUrl());
            for (String line : body.lines().toList()) {
                String s = line.trim();
                if (s.isEmpty() || s.startsWith("#")) {
                    continue;
                }
                // hosts 格式： "<ip>\t<domain>"，分隔符可能是空格或制表符。
                //
                // ★ 这里有个实测踩到的坑：这份 hosts 表里有 300 来行带**行内注释**，
                //   形如 `0.0.0.0 delb.myspace.com #[ad.yieldmanager.com]`。
                //   如果按"取最后一个字段"解析，会把真实域名丢掉、换成一个 `#[...]` 垃圾串
                //   —— 既污染数据也让那条真实黑名单条目失效（实测缓存里多出 77 条 `#[...]`）。
                //   所以必须取**第 2 个字段**（hosts 格式固定是"IP 域名"），
                //   并用域名形态正则把 `#...`、`::1` 这类非域名挡在外面。
                String[] parts = s.split("\\s+");
                if (parts.length < 2) {
                    continue;
                }
                String domain = parts[1].trim().toLowerCase(Locale.ROOT);
                if (domain.isEmpty() || SKIP_HOSTS.contains(domain) || !HOSTNAME.matcher(domain).matches()) {
                    continue;
                }
                hosts.add(domain);
            }
            hostsOk = true;
            newMeta.put(BlocklistSnapshot.META_HOSTS_FETCHED_AT, LocalDateTime.now().format(FETCH_TS));
            newMeta.put(BlocklistSnapshot.META_HOSTS_COUNT, String.valueOf(hosts.size()));
            report.getSources().put("StevenBlack", "ok entries=" + hosts.size());
        } catch (Exception e) {
            // ── 源② fallback（2026-10-21）：raw.githubusercontent.com 在本机网络也不通
            //    （connect timeout），官方地址失败时改走 jsDelivr 镜像（同一份 StevenBlack/hosts）。
            boolean hostsMirrorOk = false;
            try {
                String body = httpGet(properties.getHostsMirrorUrl());
                int n = 0;
                for (String line : body.lines().toList()) {
                    String s = line.trim();
                    if (s.isEmpty() || s.startsWith("#")) {
                        continue;
                    }
                    String[] parts = s.split("\\s+");
                    if (parts.length < 2) {
                        continue;
                    }
                    String domain = parts[1].trim().toLowerCase(Locale.ROOT);
                    if (domain.isEmpty() || SKIP_HOSTS.contains(domain) || !HOSTNAME.matcher(domain).matches()) {
                        continue;
                    }
                    if (hosts.add(domain)) {
                        n++;
                    }
                }
                if (n > 0) {
                    hostsMirrorOk = true;
                    hostsOk = true;
                    newMeta.put(BlocklistSnapshot.META_HOSTS_FETCHED_AT, LocalDateTime.now().format(FETCH_TS));
                    newMeta.put(BlocklistSnapshot.META_HOSTS_COUNT, String.valueOf(hosts.size()));
                    report.getSources().put("StevenBlack",
                            "ok(mirror jsDelivr) entries=" + n + " ｜ 官方源失败：" + e.getClass().getSimpleName());
                    log.info("StevenBlack 官方源失败，镜像可用：entries={}", n);
                }
            } catch (Exception me) {
                log.warn("StevenBlack 镜像也失败：{}", me.getMessage());
            }
            if (!hostsMirrorOk) {
                report.getSources().put("StevenBlack", "FAILED " + e.getClass().getSimpleName() + ": " + e.getMessage());
                log.warn("刷新 StevenBlack hosts 失败（官方与镜像都不可用）：{}", e.getMessage());
            }
        }

        report.setOk(urlhausOk || hostsOk);

        if (!report.isOk()) {
            // 两个源都失败 ⇒ 离线降级：保留旧快照，不写文件，如实报错。
            //
            // ★ 两种"失败"要分开说：有缓存时是"降级仍可用"，
            //   完全没有缓存时如果还写"继续沿用上一次缓存"，就是在说一句不存在的话
            //   （实测在"空缓存 + feed 不可达"的组合下踩到过）。
            lastRefreshError = snapshot.loaded()
                    ? "两个 feed 均刷新失败，继续沿用上一次缓存"
                    : "两个 feed 均刷新失败，且本地没有任何可用缓存（本次只能跑自建形态规则）";
            report.setError(lastRefreshError);
            report.setUsedCacheFallback(true);
            report.setBlocklistVersion(snapshot.versionText());
            report.setEntries(snapshot.urlhausUrlCount(), snapshot.urlhausHostCount(), snapshot.blacklistHostCount());
            report.setFinishedAt(LocalDateTime.now());
            return report;
        }

        // 只写"成功的那部分"对应的文件：一个源失败时不能把它覆盖成空文件
        try {
            if (urlhausOk) {
                writeLines(dir.resolve(BlocklistSnapshot.FILE_URLHAUS_URLS), uhUrls);
                writeLines(dir.resolve(BlocklistSnapshot.FILE_URLHAUS_HOSTS), uhHosts);
            } else {
                // 该源失败：沿用旧数据，并把旧的 fetchedAt 原样搬到新 meta 里
                uhUrls = snapshotSetUrlhausUrls();
                uhHosts = snapshotSetUrlhausHosts();
                copyMetaIfMissing(newMeta, BlocklistSnapshot.META_URLHAUS_FETCHED_AT);
                copyMetaIfMissing(newMeta, BlocklistSnapshot.META_URLHAUS_FEED_UPDATED);
            }
            if (hostsOk) {
                writeLines(dir.resolve(BlocklistSnapshot.FILE_HOSTS), hosts);
            } else {
                hosts = snapshotSetHosts();
                copyMetaIfMissing(newMeta, BlocklistSnapshot.META_HOSTS_FETCHED_AT);
            }
            if (urlhausOk) {
                uhUrls = readLines(dir.resolve(BlocklistSnapshot.FILE_URLHAUS_URLS));
                uhHosts = readLines(dir.resolve(BlocklistSnapshot.FILE_URLHAUS_HOSTS));
            }
            if (hostsOk) {
                hosts = readLines(dir.resolve(BlocklistSnapshot.FILE_HOSTS));
            }
            newMeta.put(BlocklistSnapshot.META_URLHAUS_URL_COUNT, String.valueOf(uhUrls.size()));
            newMeta.put(BlocklistSnapshot.META_URLHAUS_HOST_COUNT, String.valueOf(uhHosts.size()));
            newMeta.put(BlocklistSnapshot.META_HOSTS_COUNT, String.valueOf(hosts.size()));
            writeMeta(dir.resolve(BlocklistSnapshot.FILE_META), newMeta);
        } catch (IOException e) {
            log.warn("写入黑名单缓存失败：{}", e.getMessage());
        }

        snapshot = new BlocklistSnapshot(uhUrls, uhHosts, hosts, newMeta, true);
        lastRefreshError = null;
        report.setUsedCacheFallback(!(urlhausOk && hostsOk));
        report.setBlocklistVersion(snapshot.versionText());
        report.setEntries(snapshot.urlhausUrlCount(), snapshot.urlhausHostCount(), snapshot.blacklistHostCount());
        report.setFinishedAt(LocalDateTime.now());
        log.info("T76 链接危险调查：黑名单刷新完成 —— url={} host={} hosts域名={}，版本={}",
                snapshot.urlhausUrlCount(), snapshot.urlhausHostCount(), snapshot.blacklistHostCount(),
                snapshot.versionText());
        return report;
    }

    private Set<String> snapshotSetUrlhausUrls() {
        Set<String> s = new HashSet<>();
        // 从旧文件重新读（快照本身不暴露内部集合，保持不可变契约）
        s.addAll(readLines(cacheDir().resolve(BlocklistSnapshot.FILE_URLHAUS_URLS)));
        return s;
    }

    private Set<String> snapshotSetUrlhausHosts() {
        return new HashSet<>(readLines(cacheDir().resolve(BlocklistSnapshot.FILE_URLHAUS_HOSTS)));
    }

    private Set<String> snapshotSetHosts() {
        return new HashSet<>(readLines(cacheDir().resolve(BlocklistSnapshot.FILE_HOSTS)));
    }

    private void copyMetaIfMissing(Map<String, String> target, String key) {
        if (!target.containsKey(key)) {
            String v = snapshot.meta().get(key);
            if (v != null) {
                target.put(key, v);
            }
        }
    }

    /** hosts 文件里必须跳过的本机/占位条目，否则每个 URL 都会命中。 */
    private static final Set<String> SKIP_HOSTS = Set.of(
            "localhost", "localhost.localdomain", "local", "broadcasthost", "ip6-localhost",
            "ip6-loopback", "0.0.0.0", "::1", "127.0.0.1");

    /**
     * 合法域名形态：至少两段，每段由字母数字与连字符组成且不以连字符开头/结尾。
     *
     * <p>它同时是一次**输入校验**：feed 是外部数据，里面既有 `#[ad.yieldmanager.com]`
     * 这种行内注释残留，也有 `0.0.0.0` 这类占位。不校验就会把垃圾写进缓存、
     * 让"黑名单条数"变成一个不可信的数字。
     */
    private static final java.util.regex.Pattern HOSTNAME = java.util.regex.Pattern.compile(
            "[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+");

    // ==================== 工具 ====================

    private Path cacheDir() {
        return Paths.get(properties.effectiveCacheDir());
    }

    private void writeLines(Path p, Set<String> lines) throws IOException {
        List<String> sorted = new ArrayList<>(lines);
        sorted.sort(String::compareTo);
        Path tmp = Paths.get(p.toString() + ".tmp");
        Files.write(tmp, sorted, StandardCharsets.UTF_8);
        Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
    }

    private void writeMeta(Path p, Map<String, String> meta) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# T76 链接危险调查 本地黑名单元数据（由 job-service 或 refresh-blocklist.sh 写入）\n");
        for (Map.Entry<String, String> e : meta.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        Path tmp = Paths.get(p.toString() + ".tmp");
        Files.write(tmp, sb.toString().getBytes(StandardCharsets.UTF_8));
        Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * 带**短超时**的 GET（2026-10-21）：官方 urlhaus.abuse.ch 在部分网络下会一直挂到读超时
     * （实测一次刷新 120s+ 还没回来）。给"可能不可达"的源单独一个短超时，失败就立刻走镜像，
     * 别让一次刷新把管理员页面卡死。
     */
    private String httpGet(String url, int connectMs, int readMs) {
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(connectMs);
        f.setReadTimeout(readMs);
        RestClient quick = RestClient.builder().requestFactory(f).build();
        String body = quick.get().uri(URI.create(url)).retrieve().body(String.class);
        if (body == null || body.isEmpty()) {
            throw new IllegalStateException("响应为空：" + url);
        }
        return body;
    }

    private String httpGet(String url) {
        if (http == null) {
            synchronized (this) {
                if (http == null) {
                    SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
                    f.setConnectTimeout(10_000);
                    f.setReadTimeout(properties.effectiveTimeoutSeconds() * 1000);
                    http = RestClient.builder().requestFactory(f).build();
                }
            }
        }
        String body = http.get().uri(URI.create(url)).retrieve().body(String.class);
        if (body == null || body.isEmpty()) {
            throw new IllegalStateException("响应为空：" + url);
        }
        return body;
    }

    /**
     * 引号感知的 CSV 拆分。
     *
     * <p>URLhaus 的 {@code tags} 列本身就是 {@code "32-bit,elf,mips,Mozi"} ——
     * 里面有逗号。<b>用 {@code String.split(",")} 拆会把 url 列之后全部错位</b>，
     * 所以这里必须自己走一遍引号状态机。（不引 CSV 库：铁律"不引新依赖"。）
     */
    static List<String> splitCsv(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuote) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        sb.append('"');
                        i++;
                    } else {
                        inQuote = false;
                    }
                } else {
                    sb.append(c);
                }
            } else if (c == '"') {
                inQuote = true;
            } else if (c == ',') {
                out.add(sb.toString());
                sb.setLength(0);
            } else {
                sb.append(c);
            }
        }
        out.add(sb.toString());
        return out;
    }

    /** 剥掉 ASCII 边框注解行尾部的 '#' 与空白。 */
    static String stripBannerTail(String s) {
        String t = s == null ? "" : s.trim();
        while (t.endsWith("#")) {
            t = t.substring(0, t.length() - 1).trim();
        }
        return t;
    }

    /** 从 URL 里取小写 host（去端口/路径/大小写）。取不到返回 null。 */
    static String hostOf(String url) {
        if (url == null) {
            return null;
        }
        try {
            URI u = URI.create(url.trim());
            String h = u.getHost();
            if (h != null && !h.isEmpty()) {
                return h.toLowerCase(Locale.ROOT);
            }
        } catch (Exception ignored) {
            // 落到下面的兜底
        }
        String s = url.trim();
        int scheme = s.indexOf("://");
        if (scheme >= 0) {
            s = s.substring(scheme + 3);
        }
        int slash = s.indexOf('/');
        if (slash >= 0) {
            s = s.substring(0, slash);
        }
        int at = s.indexOf('@');
        if (at >= 0) {
            s = s.substring(at + 1);
        }
        int colon = s.indexOf(':');
        if (colon >= 0) {
            s = s.substring(0, colon);
        }
        return s.isEmpty() ? null : s.toLowerCase(Locale.ROOT);
    }

    /** 刷新结果（同时作为刷新接口的返回体）。 */
    @Getter
    public static class RefreshReport {
        private boolean ok;
        private String error;
        private boolean usedCacheFallback;
        private String blocklistVersion;
        private LocalDateTime startedAt;
        private LocalDateTime finishedAt;
        private int urlhausUrlCount;
        private int urlhausHostCount;
        private int blacklistHostCount;
        /** 每个源的原始结果（形如 {@code ok entries=...} / {@code FAILED ...}）。 */
        private final Map<String, String> sources = new LinkedHashMap<>();

        public void setOk(boolean ok) {
            this.ok = ok;
        }

        public void setError(String error) {
            this.error = error;
        }

        public void setUsedCacheFallback(boolean v) {
            this.usedCacheFallback = v;
        }

        public void setBlocklistVersion(String v) {
            this.blocklistVersion = v;
        }

        public void setStartedAt(LocalDateTime v) {
            this.startedAt = v;
        }

        public void setFinishedAt(LocalDateTime v) {
            this.finishedAt = v;
        }

        public void setEntries(int urls, int hosts, int domains) {
            this.urlhausUrlCount = urls;
            this.urlhausHostCount = hosts;
            this.blacklistHostCount = domains;
        }

        public long getDurationMs() {
            if (startedAt == null || finishedAt == null) {
                return 0;
            }
            return Duration.between(startedAt, finishedAt).toMillis();
        }
    }
}
