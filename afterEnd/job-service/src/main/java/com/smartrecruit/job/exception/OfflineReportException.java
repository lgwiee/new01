package com.smartrecruit.job.exception;

import lombok.Getter;

/**
 * 标注相关业务拒绝（T107）。沿用 {@code SubmitRateLimitedException} 的思路：
 * <b>单独一个类型</b>，让 Controller 能精确地把"限额/封禁/参数"翻成不同的业务码，
 * 而不必动 common 的 {@code GlobalExceptionHandler}（那会影响另外五个服务）。
 *
 * <p><b>为什么异常里要带 codeName</b>：工单要求前端能识别
 * {@code REPORT_LIMIT_EXCEEDED} 并显示专门的文案（"今日标注已达上限（10 条），明天再来"）。
 * 只给一个 429 数字，前端就得靠猜文案；带一个稳定的英文码，前后端之间才有一份
 * 不随文案调整而变化的契约。
 *
 * <p>响应口径与项目主口径一致：<b>HTTP 200 + body.code</b>（见 {@code Result.error}），
 * 前端 axios 拦截器只在 HTTP ≥400 时 reject，走主口径能让提示原样落到页面上。
 */
@Getter
public class OfflineReportException extends RuntimeException {

    /** 业务码：429 = 超限额，403 = 被封禁，400 = 参数/状态不允许。 */
    private final Integer code;

    /** 稳定标识，例如 {@code REPORT_LIMIT_EXCEEDED} / {@code REPORT_BANNED}。 */
    private final String codeName;

    public OfflineReportException(Integer code, String codeName, String message) {
        super(message);
        this.code = code;
        this.codeName = codeName;
    }
}
