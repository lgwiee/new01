package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 用户标注请求体（T107）：{@code POST /api/job/{jobId}/offline-report}。
 *
 * <p><b>刻意没有 userId / jobId 字段</b>：身份从 token 取、岗位从路径取。
 * 请求体里出现 userId 就等于"谁标的是调用方说了算"，那是最典型的越权入口。
 */
@Data
public class OfflineReportRequest {

    /**
     * 原因码或自由文本，可选。
     *
     * <p>前端下拉给的是 {@code page_unreachable / filled / cancelled / other}，
     * 选"其它"时用户可以补一句（也走这个字段）。后端<b>不做枚举校验</b>：
     * 用户看到的页面可能以后多一种情况，因为一个没登记的原因码拒绝整条上报，
     * 等于把"用户想告诉我们什么"这件事挡在门外。只校验长度。
     */
    private String reason;
}
