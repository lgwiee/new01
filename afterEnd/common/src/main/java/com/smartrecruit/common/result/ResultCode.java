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
    MATCH_ERROR(901, "匹配计算失败");

    private final Integer code;
    private final String message;

    ResultCode(Integer code, String message) {
        this.code = code;
        this.message = message;
    }
}