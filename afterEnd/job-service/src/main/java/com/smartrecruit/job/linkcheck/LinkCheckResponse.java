package com.smartrecruit.job.linkcheck;

import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 链接危险调查的结果。
 *
 * <p><b>设计目标只有一个：可解释。</b>用户看到的不能是一个"危险/安全"的结论，
 * 而必须能回答三个问题 —— <b>凭什么这么说</b>（{@code hits} 里每一条的来源与条目）、
 * <b>你用的数据有多新</b>（{@code blocklistVersion} / {@code blocklistAgeHours} / {@code dataStale}）、
 * <b>这次到底比对了没有</b>（{@code blocklistAvailable}）。
 *
 * <p><b>关于 {@code riskLevel} 的四档（比工单多一档，是刻意加的）</b>：
 * <ul>
 *   <li>{@code malicious} —— 命中 URLhaus（恶意 URL/host）。有实证。</li>
 *   <li>{@code suspicious} —— 命中 StevenBlack hosts，或触发自建规则。
 *       StevenBlack 是"广告 + 恶意 + 追踪"混合表，一律判恶意会产生假报警
 *       （例如 {@code doubleclick.net} 就在里面），所以降到"可疑"并要求人工判断。</li>
 *   <li>{@code safe} —— 比对过、且什么都没命中。</li>
 *   <li>{@code unknown} —— <b>本地黑名单一份都没有（{@code blocklistAvailable=false}）</b>，
 *       也没命中自建规则。<b>这不是"安全"，是"没法判"。</b>
 *       工单只列了三档，但如果硬把这种情况塞进 {@code safe}，
 *       就会出现"数据没加载却说安全"的假结论 —— 宁可多一档。</li>
 * </ul>
 */
@Data
public class LinkCheckResponse {

    /** 用户原始输入。 */
    private String inputUrl;

    /** 归一化后的 URL（补全协议、去首尾空白）。 */
    private String normalizedUrl;

    /** 提取出的 host（小写、去端口）。 */
    private String host;

    /** safe / suspicious / malicious / unknown */
    private String riskLevel;

    /** 中文标签，直接给 UI 用。 */
    private String riskLabel;

    /** 主命中来源：URLHAUS_URL / URLHAUS_HOST / STEVENBLACK / SELF_RULE / SAFE_BROWSING / NONE */
    private String matchedSource;

    /** 主命中条目（原样展示，便于用户自己去核）。 */
    private String matchedEntry;

    /** 主命中说明。 */
    private String matchedDetail;

    /** 全部命中（可能多条）。 */
    private List<Hit> hits = new ArrayList<>();

    /** 给用户的建议文案。 */
    private String advice;

    /** 检查时刻。 */
    private String checkedAt;

    /** 黑名单数据版本（人可读）。 */
    private String blocklistVersion;

    /** 黑名单数据距今小时数；取不到为 null。 */
    private Long blocklistAgeHours;

    /** 数据是否已过期（过期≠不可用，照样比对，但要显式提示）。 */
    private Boolean dataStale;

    /** 本次是否真的做了黑名单比对（false ⇒ 未命中不能读成安全）。 */
    private Boolean blocklistAvailable;

    /** 每个黑名单源的明细：键为源名，值为 fetchedAt/feedUpdated/count。 */
    private Map<String, SourceInfo> blocklistSources = new LinkedHashMap<>();

    /** 可选路径 Google Safe Browsing 的执行情况（默认 disabled）。 */
    private SafeBrowsingInfo safeBrowsing;

    /** 其它需要如实告知的说明（例如"本次为离线降级"）。 */
    private List<String> notes = new ArrayList<>();

    /** 单条命中。 */
    @Data
    public static class Hit {
        private String source;
        private String level;
        private String entry;
        private String detail;

        public Hit() {
        }

        public Hit(String source, String level, String entry, String detail) {
            this.source = source;
            this.level = level;
            this.entry = entry;
            this.detail = detail;
        }
    }

    /** 单个黑名单源的元信息。 */
    @Data
    public static class SourceInfo {
        private String fetchedAt;
        private String feedUpdated;
        private Integer count;
    }

    /** Google Safe Browsing 的执行情况。 */
    @Data
    public static class SafeBrowsingInfo {
        /** 是否已启用（配置层面）。 */
        private boolean enabled;
        /** 本次是否真的发出了请求（enabled 且 api-key 非空才会为 true）。 */
        private boolean invoked;
        /** 结论：not_configured / clean / threat / error */
        private String verdict;
        private String note;
    }
}
