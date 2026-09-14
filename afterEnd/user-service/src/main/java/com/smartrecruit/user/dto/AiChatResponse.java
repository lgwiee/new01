package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * <b>服务内部</b>接口 {@code POST /internal/ai/chat} 的响应体。
 *
 * <p>同样只带业务文案与状态，<b>不含任何 Key 片段</b>。
 */
@Data
public class AiChatResponse {

    /** 调用是否成功产出文案。 */
    private boolean ok;

    /**
     * 本次是否有可用的 AI 通道。
     *
     * <p>语义区分很重要：{@code aiAvailable=false} 表示"没有通道，别调了"（体验降级）；
     * {@code aiAvailable=true && ok=false} 表示"通道有，但上游失败了"（要把错误原因告诉用户）。
     */
    private boolean aiAvailable;

    /** 本次是否消耗了平台免费额度（true 时前端要提示"这是你的一次免费体验"）。 */
    private boolean usedFreeTrial;

    /** 通道来源：{@code own_key} / {@code free_trial} / {@code none}。 */
    private String source;

    /** 不可用或失败的原因（人类可读）。 */
    private String reason;

    /** 模型产出的文本。 */
    private String content;

    /** 实际使用的模型名。 */
    private String model;

    /** 上游 HTTP 状态码，0 表示请求没发出去。 */
    private Integer httpStatus;
}
