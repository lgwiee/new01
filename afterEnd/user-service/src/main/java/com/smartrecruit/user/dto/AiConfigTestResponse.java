package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * {@code POST /api/user/ai-config/test} 的响应体。
 *
 * <p>失败时<b>如实回显上游结果</b>（401 Key 无效 / 402 余额不足 / 429 限流 …），
 * 但不回显任何 Key 内容。
 */
@Data
public class AiConfigTestResponse {

    /** 连通性是否通过。 */
    private boolean ok;

    /** 人类可读结论（成功："连接成功"；失败：上游错误原文摘要）。 */
    private String message;

    /** 实际使用的模型名。 */
    private String model;

    /** 上游 HTTP 状态码，0 表示请求没发出去（网络/超时）。 */
    private Integer httpStatus;

    /** 本次往返耗时（毫秒）。 */
    private Long latencyMs;

    /** 本次用的是不是用户自己的 Key（false = 用了平台内置 Key 的免费额度通道）。 */
    private boolean usedOwnKey;
}
