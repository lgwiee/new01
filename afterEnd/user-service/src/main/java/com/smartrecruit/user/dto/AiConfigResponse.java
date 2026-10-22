package com.smartrecruit.user.dto;

import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/**
 * {@code GET/PUT /api/user/ai-config} 的响应体。
 *
 * <p><b>只回脱敏值</b>：{@link #apiKeyMasked} 形如 {@code sk-****abcd}，
 * 明文 Key 既不落库（库里是密文）也绝不出现在任何响应里。
 *
 * <p><b>T98 之后这个 DTO 里有两套字段并存，别当冗余删掉</b>：
 * <ul>
 *   <li>{@link #providers} / {@link #activeProvider} / {@link #activeChannel} 是新结构；</li>
 *   <li>{@code provider/baseUrl/model/apiKeyMasked/hasOwnKey} 这组扁平字段是
 *       <b>兼容旧前端</b>的投影 —— 值取自"默认通道"，旧页面不改也能正常显示。</li>
 * </ul>
 * 等旧版页面彻底下线后再删那组扁平字段。
 */
@Data
public class AiConfigResponse {

    /** T98：三个 provider 通道。**永远 3 条**（没配过的也返回，hasKey=false）。 */
    private List<AiProviderView> providers;

    /** 当前实际会使用的 provider（走免费额度时是 deepseek）；没有可用通道时为 null。 */
    private String activeProvider;

    /** 当前通道：{@code own_key} / {@code free_trial} / {@code none}。 */
    private String activeChannel;

    /** 兼容字段：默认通道的 provider（无默认时取 deepseek 预设）。 */
    private String provider;

    private String baseUrl;

    private String model;

    /** 脱敏后的用户 Key，如 {@code sk-****abcd}；没填过则为 null。 */
    private String apiKeyMasked;

    /** 用户是否已保存自己的 Key。 */
    private boolean hasOwnKey;

    /** 平台一次性免费额度是否已用掉。 */
    private boolean freeUsed;

    /** 服务端是否配置了平台内置 Key（来自环境变量，只读不写）。 */
    private boolean platformKeyConfigured;

    /** 综合结论：当前是否还能用 AI 增强功能。 */
    private boolean canUseAI;

    /** 不能用的原因（人类可读），能用时为 null。 */
    private String reason;

    /** 当日已用次数。 */
    private Integer usedToday;

    /** 每日上限，0 = 不限。 */
    private Integer dailyQuota;

    private LocalDate lastUsedDate;
}
