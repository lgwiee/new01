package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * {@code GET /api/user/ai-config/quota} 的响应体。
 *
 * <p>前端用它决定要不要弹「请填写自己的 API Key」。
 * <b>它只描述状态、不做调用、不消耗额度。</b>
 */
@Data
public class AiQuotaResponse {

    /** 平台一次性免费额度是否已用。 */
    private boolean freeUsed;

    /** 当前是否还能用 AI 增强（true = 有自己 Key，或免费额度还没用且平台已配 Key）。 */
    private boolean canUseAI;

    /** 不能用时的人类可读原因；能用时给一句说明当前走的是哪条通道。 */
    private String reason;

    /** 当前走的通道：{@code own_key} / {@code free_trial} / {@code none}。 */
    private String channel;

    /**
     * 当前<b>默认通道</b>的 provider（T98；T100 起保证非空）：
     * {@code deepseek} / {@code zhipu} / {@code openai}；没有任何默认通道时取 {@code deepseek} 预设。
     *
     * <p>它与 {@link #channel} 是两个维度：provider 说"默认是哪一家"，
     * channel 说"这一次走的是自己的 Key、平台免费额度，还是根本没有可用通道"。
     */
    private String activeProvider;

    /** 默认通道是否已配好 Key（T100，与 {@code AiConfigResponse#activeProviderReady} 同义）。 */
    private boolean activeProviderReady;

    private boolean hasOwnKey;

    private boolean platformKeyConfigured;

    private String apiKeyMasked;

    private Integer usedToday;

    /**
     * 每日调用上限。<b>0（或 null）= 不限</b>；正数 = 当日最多调这么多次，
     * 超过后所有通道（自己的 Key / 平台免费额度）都会被拒绝，次日 00:00 自动重置。
     *
     * <p>K3 之前这个值只是"存着给前端显示"，代码里没有任何一处读它 —— 现在由
     * {@code UserAiConfigService#quotaRejection} 真正执行。
     */
    private Integer dailyQuota;

    /** 免费额度剩余次数：0 或 1（本项目口径为"每用户一次免费"）。 */
    private int freeRemaining;
}
