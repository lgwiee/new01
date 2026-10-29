package com.smartrecruit.job.platform;

import java.util.Locale;
import java.util.Map;

/**
 * 平台标识的<b>唯一</b>定义处（T151）。
 *
 * <h3>为什么要有这个类</h3>
 * 改造前平台名字面量散在三处：{@code BossApiClient.PLATFORM_BOSS/PLATFORM_LIEPIN/PLATFORM_ZHILIAN}
 * （其中 {@code PLATFORM_ZHILIAN} <b>从来没被任何代码引用过</b>）、
 * {@code JobIngestServiceImpl} 里若干 {@code "boss"} 字面量、以及采集端自己的 key 表
 * （{@code boss_agent_cli/platforms/_REGISTRY}，取值是 {@code zhipin}/{@code zhilian}）。
 * 加第四个平台时要在这三处各找一遍，漏一处就是运行期才发现的问题。
 *
 * <h3>为什么 boss 与 zhipin 是同一个平台的两个名字</h3>
 * job-service 内部与数据库 {@code job.source} 用的是 {@code boss}
 * （T23 之前就写死了这个词，改了要动存量数据）；而采集端与 admin-service 的下发参数用
 * {@code zhipin}（{@code CrawlTaskServiceImpl.ALLOWED_PLATFORMS}）。
 * 两者是同一件事，{@link #normalize(String)} 负责把它们收成同一个 key。
 *
 * <p><b>⚠️ normalize 只用于"查注册表"，不用于写 {@code job.source}。</b>
 * {@code resolveSource} 的取值口径（显式 source &gt; item.source &gt; platform &gt; boss）
 * 一个字都不能改 —— 那会改变已经入库数据的来源标识，属于数据事故。
 */
public final class Platforms {

    /** BOSS 直聘。job-service 与库里的规范写法。 */
    public static final String BOSS = "boss";

    /** 采集端 / admin-service 对 BOSS 的叫法。 */
    public static final String ZHIPIN = "zhipin";

    /** 猎聘。 */
    public static final String LIEPIN = "liepin";

    /** 智联招聘。 */
    public static final String ZHILIAN = "zhilian";

    /** 缺省平台（T23 之前的行为：不传 platform 就当 boss）。 */
    public static final String DEFAULT = BOSS;

    /**
     * 别名 → 规范 key。只登记"确实是同一个平台"的别名；
     * 不在这里的词（如 {@code 51job}）应当<b>查不到</b>，而不是被猜成某个平台。
     */
    private static final Map<String, String> ALIASES = Map.of(
            "boss", BOSS,
            "zhipin", BOSS,
            "liepin", LIEPIN,
            "zhilian", ZHILIAN
    );

    private Platforms() {
    }

    /**
     * 把平台名收成注册表 key：去空白、转小写、按 {@link #ALIASES} 归一。
     *
     * @param platform 原始平台名，允许 null / 空白（按 {@link #DEFAULT} 处理）
     * @return 规范 key；<b>未登记的取值原样返回</b>（小写化），由注册表决定"没有这个平台"
     */
    public static String normalize(String platform) {
        if (platform == null || platform.isBlank()) {
            return DEFAULT;
        }
        String key = platform.trim().toLowerCase(Locale.ROOT);
        return ALIASES.getOrDefault(key, key);
    }

    /** 是否是我们认识（已登记）的平台名。用于"要不要报错"的判断，不用于查表。 */
    public static boolean isKnown(String platform) {
        return ALIASES.containsKey(platform == null ? "" : platform.trim().toLowerCase(Locale.ROOT));
    }
}
