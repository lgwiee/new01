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

    private boolean hasOwnKey;

    private boolean platformKeyConfigured;

    private String apiKeyMasked;

    private Integer usedToday;

    /** 0 = 不限（用户自带 Key 时）。 */
    private Integer dailyQuota;

    /** 免费额度剩余次数：0 或 1（本项目口径为"每用户一次免费"）。 */
    private int freeRemaining;
}
