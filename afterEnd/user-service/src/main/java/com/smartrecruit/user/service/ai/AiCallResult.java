package com.smartrecruit.user.service.ai;

/**
 * 一次 AI 上游调用的结果（成功或失败，都以对象形式返回，不抛异常）。
 *
 * @param ok         是否成功拿到文案
 * @param httpStatus 上游 HTTP 状态码；0 表示请求根本没拿到响应（网络不通/超时）
 * @param message    失败原因（人类可读，已含上游错误摘要）
 * @param content    成功时的模型产出
 */
public record AiCallResult(boolean ok, int httpStatus, String message, String content) {

    public static AiCallResult ok(int httpStatus, String content) {
        return new AiCallResult(true, httpStatus, null, content);
    }

    public static AiCallResult fail(int httpStatus, String message) {
        return new AiCallResult(false, httpStatus, message, null);
    }
}
