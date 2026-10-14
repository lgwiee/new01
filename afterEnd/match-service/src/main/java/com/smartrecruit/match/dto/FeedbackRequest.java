package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * 问题反馈的请求体（T78 ②-1）。
 *
 * <p><b>没有 userId 字段</b>：反馈人一律由服务端从 token 解析 ——
 * 一旦允许前端传，就等于允许"以别人的名义提反馈"。
 */
@Data
public class FeedbackRequest {

    /** 反馈类型，取值见 {@code FeedbackServiceImpl.ALLOWED_TYPES}（不合法会被 400 拒绝）。 */
    private String type;

    /**
     * 反馈正文（必填）。
     *
     * <p>上限 500 与 {@code notification.content varchar(500)} 严格一致：
     * 超限<b>直接报错并告知当前字数</b>，绝不静默截断（工单 §B-1 的 R2-3 要求）——
     * 用户写了 600 字却被悄悄砍到 500，他会以为管理员看到了完整内容。
     */
    private String content;
}
