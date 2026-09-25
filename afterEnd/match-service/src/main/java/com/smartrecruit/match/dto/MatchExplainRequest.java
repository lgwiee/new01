package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * {@code POST /api/match/explain} 的请求体（T16/P2）。
 *
 * <p>只需要"哪份简历 + 哪个岗位"：规则部分复用 P1 的五维引擎现算，
 * 不需要前端把算好的结果再传回来（那会多一条可以造假的输入路径）。
 *
 * <p><b>T62：{@link #userId} 已不再被服务端读取，别再用它。</b>
 * 该端点已改为"必须登录"：身份一律以 {@code Authorization} 头为准，
 * 未登录直接 401。改前那个字段是"未登录时的兜底身份"，而那条兜底分支
 * （{@code MatchServiceImpl.explain()} 里的 {@code effectiveUserId == null}）
 * 是一段<b>死代码</b>，已随 T62 删除。
 *
 * <p>字段本身暂时保留：仅为兼容旧前端 / 旧调用方发来的报文不因未知字段报错，
 * 传了也会被<b>忽略</b>。（已知的接口冗余，建议后续清理，见交付报告遗留项。）
 */
@Data
public class MatchExplainRequest {

    private Long resumeId;

    private Long jobId;

    /** 已废弃：T62 起服务端不再读取它，身份以 Authorization 头为准。 */
    private Long userId;
}
