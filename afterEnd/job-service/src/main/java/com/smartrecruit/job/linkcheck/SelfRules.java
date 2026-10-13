package com.smartrecruit.job.linkcheck;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 第三张表：<b>自建启发式规则</b>。
 *
 * <p><b>定位（很重要，别把它讲成"检测引擎"）</b>：它不下"恶意"的结论，
 * 只下"这里有点不对劲，值得你自己再看一眼"。所以它产出的 {@link Hit}
 * 一律是 {@code suspicious}，永远不会把一条链接判成 {@code malicious} ——
 * 判"恶意"必须有黑名单实证，不能靠猜。
 *
 * <p><b>为什么刻意做得这么少</b>：工单原话是"你要加就加，别过度"。
 * 规则越多，误报越多，最后用户会学会无视所有告警 —— 那比没有告警更糟。
 * 这里只留 6 条**低误报**的：每一条都能在详情文案里说清楚"为什么我觉得可疑"。
 */
public final class SelfRules {

    private SelfRules() {
    }

    /** Freenom 系免费顶级域 —— 历史上被恶意注册滥用得最集中的一批。 */
    private static final Set<String> HIGH_RISK_TLDS = Set.of("tk", "ml", "ga", "cf", "gq");

    /** IPv4 字面量（四段 0-255）。 */
    private static final Pattern IPV4 = Pattern.compile(
            "^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");

    /** 单条命中。 */
    public record Hit(String rule, String entry, String detail) {
    }

    /**
     * 对一条已经归一化好的 URL 跑全部规则。
     *
     * @param scheme 小写协议（http / https / 其他）
     * @param host   小写 host（不含端口）
     * @param port   端口，无则 -1
     * @param userInfo 是否存在 userinfo（URL 里的 {@code user@host}）
     * @param url    完整归一化 URL
     */
    public static List<Hit> evaluate(String scheme, String host, int port, boolean userInfo, String url) {
        List<Hit> hits = new ArrayList<>();
        if (host == null) {
            host = "";
        }

        // ① 非 http/https —— javascript: / data: / file: 这类协议在"投递链接"场景没有正当理由
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            hits.add(new Hit("SELF_RULE_SCHEME", scheme + ":",
                    "链接使用的不是 http/https 协议（" + scheme + ":），浏览器打开后可能执行脚本或读取本地文件，请勿直接访问。"));
        }

        // ② IP 直连 —— 正规招聘官网几乎不会用一个裸 IP
        if (IPV4.matcher(host).matches() || (host.startsWith("[") && host.contains(":"))) {
            hits.add(new Hit("SELF_RULE_IP_HOST", host,
                    "链接直接指向 IP 地址而不是域名，无法从地址判断归属方，正规企业官网很少这样。"));
        }

        // ③ 裸露的 userinfo —— http://www.zhipin.com@evil.com/ 这种写法会让地址栏前半段看着像真域名
        if (userInfo) {
            hits.add(new Hit("SELF_RULE_USERINFO", url,
                    "URL 的域名部分带有 @ 符号，它前面那段内容会被刻意做得像目标网站，实际访问的是 @ 之后的地址。"));
        }

        // ④ Punycode（xn--）—— 同形字钓鱼的常见载体
        if (host.contains("xn--")) {
            hits.add(new Hit("SELF_RULE_PUNYCODE", host,
                    "域名使用了 Punycode 编码（xn--），可能由形近字符伪装成某个已知网站。"));
        }

        // ⑤ 子域层级过深
        int labels = host.isEmpty() ? 0 : host.split("\\.").length;
        if (labels >= 5) {
            hits.add(new Hit("SELF_RULE_DEEP_SUBDOMAIN", host,
                    "域名层级异常深（" + labels + " 级），常用来自建一个看起来像官方域名的子域名。"));
        }

        // ⑥ 高风险免费顶级域
        String tld = tldOf(host);
        if (tld != null && HIGH_RISK_TLDS.contains(tld)) {
            hits.add(new Hit("SELF_RULE_RISKY_TLD", "." + tld,
                    "顶级域 ." + tld + " 属于免费注册域名，被批量用于恶意链接的比例较高（但正常站点也可能使用，本条仅作提示）。"));
        }

        // ⑦ 端口不是 80/443 —— 正规站点基本都走标准端口
        if (port > 0 && port != 80 && port != 443) {
            hits.add(new Hit("SELF_RULE_ODD_PORT", ":" + port,
                    "链接使用非标准端口 " + port + "，正常网站很少这样，但也可能是对方服务配置如此。"));
        }

        return hits;
    }

    private static String tldOf(String host) {
        if (host == null || host.isEmpty()) {
            return null;
        }
        int i = host.lastIndexOf('.');
        if (i < 0 || i == host.length() - 1) {
            return null;
        }
        return host.substring(i + 1).toLowerCase(Locale.ROOT);
    }
}
