package com.smartrecruit.job.exception;

/**
 * 投稿触发频控时抛出（T78 ④-6）。
 *
 * <p><b>为什么单独一个类型</b>（沿用 T29 {@code CompanyVerifyLimitException} 的思路）：
 * 目标响应码是 <b>429</b>，而 {@code IllegalArgumentException} 在 common 的全局处理器里
 * 被固定映射成 400 —— 复用它会得到"参数错误"的文案，前端也就无法区分
 * "你写错了"与"你投太快了"这两种完全不同的用户动作。
 * 单独一个类型让 Controller 能精确地把它翻成 429，不必动 common 的全局处理器
 * （那会影响另外五个服务）。
 *
 * <p>与 T29 的一个差别：T29 用 {@code @ResponseStatus(400)} 返回了<b>真实 HTTP 400</b>，
 * 而这里回的是 <b>HTTP 200 + body.code=429</b> —— 跟本项目"业务上不同意 → HTTP 200 + code"
 * 的主口径保持一致（401/403 在 Controller 层也是这么回的）。前端 axios 拦截器
 * 只对 HTTP ≥400 走 reject 分支，走主口径才能让"投稿太频繁"这句话原样落到页面上。
 */
public class SubmitRateLimitedException extends RuntimeException {

    public SubmitRateLimitedException(String message) {
        super(message);
    }
}
