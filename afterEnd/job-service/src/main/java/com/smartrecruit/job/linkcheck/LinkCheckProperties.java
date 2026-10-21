package com.smartrecruit.job.linkcheck;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.io.File;

/**
 * T76 链接危险调查的配置项。
 *
 * <p><b>为什么全部可配而不是写死常量</b>（沿用 {@code CompanyVerifyProperties} 的理由）：
 * 换一台机器、换一个网络环境，可用的镜像站 / feed 地址都可能变；
 * 演示时如果拉不到 feed，只需要把 {@code cache-dir} 指到已有的缓存目录，
 * 系统回到"用上次缓存 + 明确告知数据有多新"的降级态 —— 而不是现场改代码。
 *
 * <p><b>本功能的三条铁律（与 T74 §4 结论一致）</b>：
 * <ol>
 *   <li><b>零 key</b>：默认路径完全不使用任何 API key；</li>
 *   <li><b>零额度</b>：拉的是公开批量 feed，不是按次计费的查询 API；</li>
 *   <li><b>不把用户 URL 外发</b>：比对全部在本地内存里做，检查动作不发生任何出网请求
 *       （只有"刷新黑名单"会出网，且请求体里没有任何用户数据）。</li>
 * </ol>
 *
 * <p>配置示例（application.yaml）：
 * <pre>
 * smart-recruit:
 *   link-check:
 *     enabled: true
 *     cache-dir: ${SMARTRECRUIT_BLOCKLIST_DIR:${user.home}/.smart-recruit/blocklist}
 *     urlhaus-url: https://urlhaus.abuse.ch/downloads/csv_recent/
 *     hosts-url: https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts
 *     refresh-timeout-seconds: 90
 *     refresh-interval-hours: 24
 *     stale-after-hours: 48
 *     refresh-on-startup-if-missing: true
 *     safe-browsing:
 *       enabled: false      # ★ 默认关闭；填了 api-key 也还要显式打开
 *       api-key: ""         # ★ 留空 = 不调用
 * </pre>
 */
@Data
@Component
@ConfigurationProperties(prefix = "smart-recruit.link-check")
public class LinkCheckProperties {

    /**
     * 总开关。false 时接口仍可访问，但只跑"自建规则"这一张表，
     * 并明确告知"本地黑名单未加载"。做成开关而不是删代码，
     * 是为了在一台连不上外网的机器上也能完整跑起来。
     */
    private boolean enabled = true;

    /**
     * 黑名单缓存目录（本地文件）。
     *
     * <p>刻意不用 {@code java.io.tmpdir}：临时目录会被系统清理，
     * 而"离线降级"依赖的正是这份缓存长期存在。
     * 留空则回落到 {@code ~/.smart-recruit/blocklist}。
     */
    private String cacheDir = "";

    /** URLhaus 批量 feed（CSV，含 url 列，注解头里有 Last updated 可当版本）。 */
    private String urlhausUrl = "https://urlhaus.abuse.ch/downloads/csv_recent/";

    /** StevenBlack hosts（MIT）。 */
    private String hostsUrl = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts";

    /**
     * URLhaus 的**镜像**地址（2026-10-21 新增）。
     *
     * <p>背景：官方 `urlhaus.abuse.ch` 在部分网络下不可达（本机实测 connect timeout 8s），
     * 会让黑名单永远停在旧缓存、界面一直显示"已过期"。改为拉 jsDelivr 上的 URLhaus 派生域名表
     * （curbengh/urlhaus-filter，malware-filter 的 GitHub 镜像，每日更新）。
     * 代价：镜像只有域名、没有逐条 URL ⇒ 只支撑 host 级命中；URL 级精确命中退化。
     * 官方源可达时仍优先用官方源。
     */
    private String urlhausMirrorUrl =
            "https://cdn.jsdelivr.net/gh/curbengh/urlhaus-filter@master/urlhaus-filter-domains.txt";

    /**
     * StevenBlack hosts 的**镜像**（2026-10-21 新增）。
     * 官方地址走 raw.githubusercontent.com，本机网络不可达；jsDelivr 上的同一份文件可用。
     */
    private String hostsMirrorUrl = "https://cdn.jsdelivr.net/gh/StevenBlack/hosts@master/hosts";

    /** 单次 feed 下载的超时（秒）。4.5MB 的 URLhaus 实测 1.9s，给足余量。 */
    private int refreshTimeoutSeconds = 90;

    /**
     * 定时刷新间隔（小时）。0 或负数 = 关闭定时刷新，只保留手动刷新。
     *
     * <p>用自建的单线程 {@code ScheduledExecutorService} 而不是 Spring 的
     * {@code @Scheduled}：本服务此前<b>没有任何定时任务</b>（见 SecurityConfig 的
     * 内部调用核对结论），为了一个拉黑名单的活去开 {@code @EnableScheduling}
     * 会把"job-service 没有后台定时任务"这个已验证事实推翻。
     */
    private int refreshIntervalHours = 24;

    /**
     * 超过这个小时数就认为黑名单数据"过期"。
     *
     * <p>过期 ≠ 不可用：过期数据照样参与比对，但返回体里
     * {@code dataStale=true} 且建议文案会明确写出"数据可能已过时"，
     * 避免把"没查到"读成"安全"。
     */
    private int staleAfterHours = 48;

    /**
     * 启动时若缓存缺失（或已过期）是否自动异步拉一次。
     *
     * <p>默认 true：用户的诉求是"不要让我操作"——
     * 首次部署不应该让人先去手敲一条刷新命令才能用。
     * 走异步、且只在缺/过期时触发，所以正常启动不受影响。
     */
    private boolean refreshOnStartupIfMissing = true;

    /** T76 §B3：可选的 Google Safe Browsing 路径（默认关闭，等用户注册）。 */
    private SafeBrowsing safeBrowsing = new SafeBrowsing();

    /** 有效缓存目录。 */
    public String effectiveCacheDir() {
        if (cacheDir != null && !cacheDir.isBlank()) {
            return cacheDir.trim();
        }
        return System.getProperty("user.home") + File.separator
                + ".smart-recruit" + File.separator + "blocklist";
    }

    /** 有效超时秒数：配置非法（≤0）时回落，避免 0 超时立刻失败。 */
    public int effectiveTimeoutSeconds() {
        return refreshTimeoutSeconds > 0 ? refreshTimeoutSeconds : 90;
    }

    /** 有效过期阈值：配置非法（≤0）时回落到 48 小时。 */
    public int effectiveStaleAfterHours() {
        return staleAfterHours > 0 ? staleAfterHours : 48;
    }

    /**
     * Google Safe Browsing 的开关与密钥。
     *
     * <p><b>为什么默认全关</b>：T74 §4.4 已核实它的限制比看起来重得多 ——
     * 仅限非商业用途、必须署名 Google、返回的"疑似恶意"措辞本身也不确定；
     * 而且一旦开启就等于<b>把用户待检查的 URL 发给 Google</b>，
     * 与本单"绝不外发用户 URL"的口径直接冲突。
     * 所以做成"用户自己去注册、显式打开"的增强项，而不是默认路径。
     */
    @Data
    public static class SafeBrowsing {
        /** 显式开关。true 且 api-key 非空才会真的出网。 */
        private boolean enabled = false;

        /** API key。留空 = 不调用 —— 空字符串是默认值，不写死任何真实 key。 */
        private String apiKey = "";

        /** v4 threatMatches:find 端点。 */
        private String endpoint = "https://safebrowsing.googleapis.com/v4/threatMatches:find";

        /** 两个条件同时满足才算"可用"。 */
        public boolean usable() {
            return enabled && apiKey != null && !apiKey.isBlank();
        }
    }
}
