package com.smartrecruit.match.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * T229：AI 找岗发送成功后，投递记录 upsert 的结果（给调用方留痕用）。
 *
 * <p>为什么不直接回 {@link ApplicationView}：调用方（{@code send()} 与对账补记）要把
 * "这次是新建还是更新、更新前是什么状态"写进 {@code apply_action_log}，
 * 而 View 里没有这两个信息，靠比较 created_at 去猜又不可靠。
 */
@Data
public class AiApplicationResult {

    private Long applicationId;

    private Long jobId;

    /** true = 这次新建了投递记录；false = 命中已有记录，只做了更新。 */
    private boolean created;

    /** 更新前的状态码；{@code created=true} 时为 null。 */
    private String statusBefore;

    /** 更新后的状态码（新建时恒为 APPLIED）。 */
    private String status;

    /** 更新后的来源码（恒为 AI）。 */
    private String source;

    /** 更新后的实际投递时间。 */
    private LocalDateTime appliedAt;
}
