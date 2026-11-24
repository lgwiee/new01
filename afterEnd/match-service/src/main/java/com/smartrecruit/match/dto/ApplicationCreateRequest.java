package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * 新建一条投递（把岗位加进流水线）。
 *
 * <p>{@code status} 不传时按"待投递"处理；想直接记一条"我昨天已经投过了"，
 * 就显式传 {@code status=APPLIED}（或中文"已投递"）—— 这条路径仍然要过状态机校验，
 * 只是起点由调用方指定，所以只允许 7 个合法码里的值，其余一律拒绝。
 *
 * <p>{@code userId} <b>不在请求体里</b>：身份一律从 Authorization 头解析，
 * 免得请求体里塞别人的 userId 就能往别人流水线里写数据。
 */
@Data
public class ApplicationCreateRequest {

    private Long jobId;

    /** 来源匹配记录 id，可空（手动加进来的没有 match）。 */
    private Long matchId;

    /** 来源渠道码；不传或认不出来时回落到 MANUAL。 */
    private String source;

    /** 初始状态码；不传时按 PENDING（待投递）。 */
    private String status;

    private String note;

    /**
     * T215 幂等键，可选。前端用 {@code crypto.randomUUID()} 生成一次，
     * 网络失败重试时复用同一个值，成功后清空。
     *
     * <p>不带时行为与 T215 之前完全一致（零 Redis 交互、每次都走业务校验）。
     * 身份仍然只从 Authorization 头取 —— 这里加的是"这次请求的编号"，
     * 不是"谁在提交"，不会变成越权入口。
     */
    private String requestId;
}
