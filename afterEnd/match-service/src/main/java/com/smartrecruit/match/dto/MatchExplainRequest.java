package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * {@code POST /api/match/explain} 的请求体（T16/P2）。
 *
 * <p>只需要"哪份简历 + 哪个岗位"：规则部分复用 P1 的五维引擎现算，
 * 不需要前端把算好的结果再传回来（那会多一条可以造假的输入路径）。
 *
 * <p>{@link #userId} 只是兜底：正常情况下服务端从 Authorization 头解析，
 * 前端不传也能用。传了也不会被无条件信任——有 token 时以 token 为准。
 */
@Data
public class MatchExplainRequest {

    private Long resumeId;

    private Long jobId;

    /** 兜底用；有 Authorization 头时忽略它。 */
    private Long userId;
}
