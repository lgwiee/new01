package com.smartrecruit.user.exception;

/**
 * 注册触发频控时抛出（T79/F6）。
 *
 * <p><b>为什么单独一个类型</b>（沿用 T78 {@code SubmitRateLimitedException} 的思路）：
 * 目标响应码是 <b>429</b>，而 {@code IllegalArgumentException} 在 common 的全局处理器里
 * 被固定映射成 400 —— 复用它会得到"参数错误"的文案，前端也就无法区分
 * "邮箱已被注册"与"你注册太快了"这两种完全不同的用户动作。
 * 单独一个类型让 Controller 能精确地把它翻成 429，不必动 common 的全局处理器
 * （那会影响另外五个服务）。
 *
 * <p><b>响应口径必须记牢</b>：回的是 <b>HTTP 200 + body.code=429</b>，
 * <b>不是</b>真实 HTTP 429。原因与 T78 完全一致：前端 axios 拦截器只对
 * HTTP ≥ 400 走 reject 分支，只有走主口径才能让"注册太频繁，请 X 分钟后再试"
 * 这句话原样落到页面上。nginx 侧另有 {@code limit_req} 会返回<b>真实</b> HTTP 429，
 * 那是传输层限流，与本处的业务频控是两个东西 —— 复验时别把两者混为一谈。
 */
public class RegisterRateLimitedException extends RuntimeException {

    public RegisterRateLimitedException(String message) {
        super(message);
    }
}
