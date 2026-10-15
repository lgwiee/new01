package com.smartrecruit.user.exception;

import com.smartrecruit.common.result.ResultCode;

/**
 * 注册时邮箱已被占用（T80/P1-a）。
 *
 * <p><b>改前的实际行为（读码确认，未实测复现）</b>：{@code UserServiceImpl#register}
 * 抛的是裸 {@code RuntimeException(ResultCode.EMAIL_ALREADY_EXISTS.getMessage())}，
 * 于是被 common 的 {@code GlobalExceptionHandler#handleRuntimeException} 兜住，
 * 走上 {@code Result.error(e.getMessage())} —— 那一行固定用
 * {@code ResultCode.ERROR.getCode()}，也就是 <b>500</b>。
 * 结果：一句"邮箱已被注册"的业务提示，被贴上了"服务器内部错误"的码。
 *
 * <p><b>为什么必须换类型</b>：605（业务码）和 500（服务端错误）在监控与排障里
 * 是两类东西 —— 500 会让人去翻服务端堆栈，而这里根本没有服务端故障。
 * 沿用 T79/F6 的做法（{@link RegisterRateLimitedException}）：单独一个类型，
 * 让 Controller 精确地把它翻成 605，<b>不动 common 的全局处理器</b>（那会影响另外五个服务）。
 *
 * <p><b>响应口径与 429 一致</b>：回 <b>HTTP 200 + body.code=605</b>，不是真实 HTTP 605
 * （605 甚至不是合法的 HTTP 状态码）。理由与 T79/F6 完全相同：前端 axios 拦截器
 * 只对 HTTP ≥ 400 走 reject 分支，只有走主口径，异常消息才有可能落到页面上。
 *
 * <p>⚠️ <b>别高估这一条的收益</b>：前端 {@code api/request.js} 的响应拦截器
 * <b>只看 401/403 两个 body code</b>，其余 code 原样 resolve。也就是说即使后端回了 605，
 * {@code Login.vue} 的 {@code handleRegister} 仍会走进 {@code setToken(data.token)}
 * 然后因 {@code data} 为 null 抛 TypeError，最终显示兜底文案"注册失败，请稍后重试"。
 * 要让"邮箱已被注册"这句话真正显示，前端还得补一句 code 判断 —— <b>那属于范围外，未做</b>。
 * 本条修的是"服务端对外口径诚实"（不再谎报 500），不是"用户可见文案"。
 */
public class EmailAlreadyExistsException extends RuntimeException {

    /** 与 {@link ResultCode#EMAIL_ALREADY_EXISTS} 同源，避免 Controller 里再硬编码一次数字。 */
    private final ResultCode resultCode;

    public EmailAlreadyExistsException(String message) {
        super(message);
        this.resultCode = ResultCode.EMAIL_ALREADY_EXISTS;
    }

    public ResultCode getResultCode() {
        return resultCode;
    }
}
