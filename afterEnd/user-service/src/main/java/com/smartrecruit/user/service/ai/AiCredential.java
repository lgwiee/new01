package com.smartrecruit.user.service.ai;

/**
 * 解析出来的"这一次调用该用哪把钥匙"。
 *
 * <p><b>整个项目里，明文 Key 只在这个对象里短暂停留</b>：
 * 由 {@code UserAiConfigService} 解密/取用，直接传给 {@code AiChatClient}，
 * 绝不写日志、绝不进响应体、绝不跨服务传递。
 *
 * @param channel  通道类型
 * @param provider 这一把钥匙属于哪家（{@code deepseek}/{@code zhipu}/{@code openai}）；
 *                 免费额度通道固定为 {@code deepseek}（平台内置 Key 是 DeepSeek 的）。
 *                 T98 新增：界面要能说清"当前通道：智谱（你自己的 Key）"，
 *                 光有 channel 说不出"哪一家"。
 * @param apiKey   明文 Key（{@link AiChannel#NONE} 时为 null）
 * @param baseUrl  上游地址
 * @param model    模型名
 * @param reason   不可用时的原因（可用时为 null）
 */
public record AiCredential(AiChannel channel, String provider, String apiKey,
                           String baseUrl, String model, String reason) {

    /**
     * 有通道并且真的拿到了 Key。
     *
     * <p><b>K3 之后请注意</b>：每日额度<b>不在这里判</b>——额度判定在
     * {@code UserAiConfigService#resolveCredential} 里，超限时直接返回
     * {@link #none(String)}，本对象拿到的是 {@code channel=NONE} + 额度原因。
     * 之所以放在上游而不是塞进 {@code usable()}：额度是"这一次能不能发请求"的门禁，
     * 与"有没有钥匙"是两件事，分开才能让 {@code reason} 区分得开（用户要能看出
     * 是"没填 Key"还是"今天用完了"）。
     */
    public boolean usable() {
        return channel != AiChannel.NONE && apiKey != null && !apiKey.isBlank();
    }

    /** 不可用：只带原因。 */
    public static AiCredential none(String reason) {
        return new AiCredential(AiChannel.NONE, null, null, null, null, reason);
    }
}
