package com.smartrecruit.match.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 草稿生成结果 —— 与 {@code MatchExplainResponse} 一样，**设计上永不失败**：
 * AI 不可用（没配 Key、额度用完、超时）时返回 {@code aiAvailable=false} + 原因，
 * HTTP 仍是 200，前端把原因显示成提示，用户可以改为手写素材。
 *
 * <p>关键约束：这个响应里的内容<b>一条都没有入库</b>。想入库必须调
 * {@code POST /api/story} 并且带 {@code confirmed=true}。
 */
@Data
public class StoryDraftResponse {

    /** 是否真的拿到了 AI 草稿。 */
    private boolean aiAvailable;

    /** 走了哪条 Key 通道：user_key / free_trial / platform / none，直接透传 user-service 的口径。 */
    private String source;

    /** 没拿到草稿时的原因（人类可读）。 */
    private String reason;

    /** 本次是否消耗了平台免费额度。 */
    private boolean usedFreeTrial;

    private String model;

    private Integer httpStatus;

    /** 取材自哪份简历；没有简历时为 null。 */
    private Long sourceResumeId;

    /** 取材时实际用了多少条简历经历（0 表示简历里没有可拆的内容）。 */
    private int factCount;

    /** 草稿列表（未入库）。 */
    private List<StoryDraftItem> drafts = new ArrayList<>();

    /** 恒为 true，给前端做文案："以下为草稿，确认后才会进入你的素材库"。 */
    private boolean confirmRequired = true;

    /** 采集耗时。 */
    private long elapsedMs;
}
