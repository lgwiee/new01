package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 采集端 {@code GET /api/jobs/detail} 的响应信封（T113）。
 *
 * <h3>为什么不复用 {@link BossSearchResponse}</h3>
 * 两者的 {@code error} 形状不一样：search 的 {@code error} 是字符串（{@code null} 或一句话），
 * detail 的是对象 {@code {"code": "TIMEOUT", "message": "..."}} —— 一个字段两种类型，
 * 复用同一个类只能靠 {@code Object} 兜住，而那会把"解析失败"变成运行期
 * {@code ClassCastException}。分开两个 DTO，各自形状写死。
 *
 * <p>{@code data} 直接复用 {@link BossJobItem}：采集端给的键名（{@code security_id} /
 * {@code description}）与列表 item 完全一致，多出来的 {@code length} 会被 Jackson 忽略
 * （Spring Boot 默认关掉了 {@code FAIL_ON_UNKNOWN_PROPERTIES}）。
 * 这样 {@code resolveJdText} 那条判定链对"列表来的"和"详情来的"是<b>同一份代码</b>，
 * 不会出现"批量能补、点名补不上"的分叉。
 */
@Data
public class BossDetailResponse {

    private Boolean ok;

    private String command;

    private BossJobItem data;

    private ErrorInfo error;

    /** 采集端的错误对象。 */
    @Data
    public static class ErrorInfo {

        /** 失败码：TIMEOUT / EMPTY_OUTPUT / PARSE_ERROR / UNKNOWN … */
        private String code;

        private String message;

        /** 拼一句人话，给异常消息用。public 是因为调用方在 client 包。 */
        public String describe() {
            if (code == null) {
                return message == null ? "未知错误" : message;
            }
            return message == null ? code : code + "：" + message;
        }
    }
}
