package com.smartrecruit.common.result;

import lombok.Getter;

/**
 * 响应码枚举
 */
@Getter
public enum ResultCode {

    // 成功
    SUCCESS(200, "操作成功"),

    // 客户端错误 4xx
    BAD_REQUEST(400, "请求参数错误"),
    UNAUTHORIZED(401, "未授权，请先登录"),
    /**
     * 请求过于频繁（T78 ④-6 最小频控）。
     *
     * <p>为什么不复用 400：投稿被频控挡下**不是"参数写错了"**，
     * 前端要据此显示"请稍后再试"而不是"参数错误"；两者的用户动作完全不同。
     */
    TOO_MANY_REQUESTS(429, "请求过于频繁，请稍后再试"),
    FORBIDDEN(403, "无权限访问"),
    NOT_FOUND(404, "资源不存在"),

    // 服务端错误 5xx
    ERROR(500, "服务器内部错误"),
    SERVICE_UNAVAILABLE(503, "服务暂不可用"),

    // 业务错误 6xx
    USER_NOT_FOUND(600, "用户不存在"),
    USER_ALREADY_EXISTS(601, "用户已存在"),
    PASSWORD_ERROR(602, "密码错误"),
    EMAIL_ALREADY_EXISTS(605, "邮箱已被注册"),
    /**
     * 账号已被禁用（T222 ①）。
     *
     * <p><b>为什么必须单独占一个码</b>：改前"密码对了但不许登录"这件事没有码可说 ——
     * 只能在 {@code login} 里抛裸 {@code RuntimeException}，被全局处理器兜成
     * code=500 / HTTP 500，监控里"账号被封"和"用户服务挂了"是同一条告警。
     *
     * <p><b>HTTP 状态由 {@code ResultStatusAdvice} 翻成 403</b>：403 = "身份是真的，
     * 但不允许做这件事"，与 401（没有有效身份）区分开。登录接口用 403，
     * 是因为这一次是<b>业务拒绝</b>而不是"登录态过期"——前端 {@code request.js}
     * 见到 401 会清 token 并跳登录页，登录页上被清一次没有意义。
     *
     * <p><b>文案刻意只说"账号已被禁用"</b>：不点名是 status 字段、不区分
     * "被禁用"与"被冻结"的内部分档，也不提封禁原因与时间 —— 这些都属于管理端信息。
     */
    USER_DISABLED(606, "账号已被禁用，请联系管理员"),
    TOKEN_EXPIRED(603, "Token已过期"),
    TOKEN_INVALID(604, "Token无效"),

    // 简历相关 7xx
    RESUME_NOT_FOUND(700, "简历不存在"),
    RESUME_PARSE_ERROR(701, "简历解析失败"),
    RESUME_UPLOAD_ERROR(702, "简历上传失败"),

    // 职位相关 8xx
    JOB_NOT_FOUND(800, "职位不存在"),
    JOB_ALREADY_EXISTS(801, "职位已存在"),

    // 匹配相关 9xx
    MATCH_NOT_FOUND(900, "匹配记录不存在"),
    MATCH_ERROR(901, "匹配计算失败"),
    /**
     * 投递文案已变更（T222 ②）。HTTP 由 {@code ResultStatusAdvice} 翻成 409。
     *
     * <p>触发场景：用户在确认弹窗里看到的是文案 A，点确认前后端（重新生成草稿）
     * 把库里的文案改成了 B。此时这次确认已经指向一份<b>用户没看过的文本</b>，
     * 唯一正确的动作是<b>不发</b>并把"你确认的那份已经变了"明确告诉用户。
     *
     * <p>语义是 409（冲突）而不是 400（参数错）：请求本身完全合法，
     * 是它与"库里当前的那份文案"撞了；重放同一个请求永远不会成功，
     * 用户必须刷新文案后重新确认 —— 这正是 409 的定义。
     */
    APPLY_GREETING_CHANGED(902, "文案已更新，请重新确认");

    private final Integer code;
    private final String message;

    ResultCode(Integer code, String message) {
        this.code = code;
        this.message = message;
    }
}