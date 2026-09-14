package com.smartrecruit.match.feign.dto;

import lombok.Data;

/**
 * user-service 内部接口 {@code POST /internal/ai/chat} 的响应体。
 *
 * <p>只含业务文案与状态，<b>不含任何 Key 片段</b>——
 * 这也是把"调用 DeepSeek"放在 user-service 的原因（验收 ⑥）。
 */
@Data
public class AiChatResponseDTO {

    private boolean ok;

    private boolean aiAvailable;

    private boolean usedFreeTrial;

    private String source;

    private String reason;

    private String content;

    private String model;

    private Integer httpStatus;
}
