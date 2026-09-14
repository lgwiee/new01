package com.smartrecruit.user.dto;

import lombok.Data;

import java.time.LocalDate;

/**
 * {@code GET/PUT /api/user/ai-config} 的响应体。
 *
 * <p><b>只回脱敏值</b>：{@link #apiKeyMasked} 形如 {@code sk-****abcd}，
 * 明文 Key 既不落库（库里是密文）也绝不出现在任何响应里。
 */
@Data
public class AiConfigResponse {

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
