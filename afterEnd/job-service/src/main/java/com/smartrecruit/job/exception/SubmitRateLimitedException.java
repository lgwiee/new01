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
 * <p>与 T29 的一个差别：T29 用 {@code @ResponseStatus(400)} 返回了<b>真实 HTTP 400</b>；
 * 这里 Controller 只把 429 放进 body，状态码由 common 的 {@code ResultStatusAdvice} 统一对齐。
 *
 * <p><b>T170 之后这句话的后半段要改</b>：改前这里回的是 HTTP 200 + body.code=429
 * （理由是"前端 axios 只对 HTTP ≥400 走 reject"）。现在 429 属于 HTTP 语义码，
 * advice 会把它翻成<b>真 HTTP 429</b>；前端 {@code request.js} 的响应拦截器对
 * "带 {@code code:number} 的响应体"会 resolve 出去，所以"投稿太频繁"这句话
 * 仍然原样落到页面上。<b>本类自己的行为没变</b>（仍只是个带消息的 RuntimeException），
 * 变的只是它所对应的传输层状态。
 */
public class SubmitRateLimitedException extends RuntimeException {

    public SubmitRateLimitedException(String message) {
        super(message);
    }
}
