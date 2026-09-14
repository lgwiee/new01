package com.smartrecruit.user.service.ai;

/**
 * AI 调用通道（T16/P2）。
 *
 * <p>三种取值一一对应需求书 5.3 的三条分支，前端也用 {@code channel} 决定提示文案。
 */
public enum AiChannel {

    /** 用用户自己在个人中心填的 Key。 */
    OWN_KEY("own_key"),

    /** 用平台内置 Key，消耗"每用户一次"的免费额度。 */
    FREE_TRIAL("free_trial"),

    /** 没有任何可用通道：免费额度已用完且用户没填 Key，或平台没配内置 Key。 */
    NONE("none");

    private final String code;

    AiChannel(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
