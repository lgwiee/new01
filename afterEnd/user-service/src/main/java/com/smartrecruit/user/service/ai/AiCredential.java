package com.smartrecruit.user.service.ai;

/**
 * 解析出来的"这一次调用该用哪把钥匙"。
 *
 * <p><b>整个项目里，明文 Key 只在这个对象里短暂停留</b>：
 * 由 {@code UserAiConfigService} 解密/取用，直接传给 {@code AiChatClient}，
 * 绝不写日志、绝不进响应体、绝不跨服务传递。
 *
 * @param channel 通道类型
 * @param apiKey  明文 Key（{@link AiChannel#NONE} 时为 null）
 * @param baseUrl 上游地址
 * @param model   模型名
 * @param reason  不可用时的原因（可用时为 null）
 */
public record AiCredential(AiChannel channel, String apiKey, String baseUrl, String model, String reason) {

    /** 有通道并且真的拿到了 Key。 */
    public boolean usable() {
        return channel != AiChannel.NONE && apiKey != null && !apiKey.isBlank();
    }

    /** 不可用：只带原因。 */
    public static AiCredential none(String reason) {
        return new AiCredential(AiChannel.NONE, null, null, null, reason);
    }
}
