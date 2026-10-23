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

    /**
     * 当前<b>默认通道</b>的 provider 名（{@code deepseek} / {@code zhipu} / {@code openai}）。
     *
     * <p><b>T100 起这条永远是确定的字符串，不会是空串或 null</b>：
     * <ul>
     *   <li>有默认通道 → 就是它（哪怕它还没配 Key）；</li>
     *   <li>还没有任何默认通道（全新用户）→ 取 {@code deepseek} 预设。</li>
     * </ul>
     * 改前这里直接取"实际解析出的凭证"的 provider，默认通道没配 Key 时解析结果是
     * {@code AiChannel.NONE}、provider 为 null，前端就拿到一个空串 —— 界面上只能显示
     * "当前通道：（空）"。让前端去猜"空串代表没配 Key 还是没设置默认"，是接口该负责的事。
     *
     * <p>注意它描述的是"<b>默认</b>是那一家"，不是"这一次真的用了那一家"：
     * 默认通道没配 Key 时会退回平台免费额度，那种情况看 {@link #activeChannel}
     * （{@code free_trial}）与 {@link #activeProviderReady}。
     */
    private String activeProvider;

    /**
     * {@link #activeProvider} 指向的通道<b>是否已经配好 Key</b>（T100 新增）。
     *
     * <p>为什么不复用 {@link #canUseAI}：两者回答的问题不同 ——
     * <ul>
     *   <li>{@code canUseAI}：<b>整个 AI 功能</b>现在能不能用（默认通道有 Key，
     *       或者还能用平台免费额度都算 true）；</li>
     *   <li>{@code activeProviderReady}：<b>默认那一家的 Key 配好了没有</b>
     *       （只有 hasKey 才算 true，不看免费额度）。</li>
     * </ul>
     * 界面上"当前通道：智谱（未配置 Key）"这句话靠它，靠 canUseAI 说不出来。
     */
    private boolean activeProviderReady;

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
