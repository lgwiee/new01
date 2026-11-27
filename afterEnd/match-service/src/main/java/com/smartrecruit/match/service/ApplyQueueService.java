package com.smartrecruit.match.service;

import com.smartrecruit.match.dto.AiLandingResult;
import com.smartrecruit.match.dto.ApplyQueueDraftResponse;
import com.smartrecruit.match.dto.ApplyQueueGreetingRequest;
import com.smartrecruit.match.dto.ApplyQueuePage;
import com.smartrecruit.match.dto.ApplyQueueSearchRequest;
import com.smartrecruit.match.dto.ApplyQueueSearchResult;
import com.smartrecruit.match.dto.ApplyQueueSendRequest;
import com.smartrecruit.match.dto.ApplyQueueStats;
import com.smartrecruit.match.dto.ApplyQueueStatusRequest;
import com.smartrecruit.match.dto.ApplyQueueView;
import com.smartrecruit.match.dto.ApplicationView;
import com.smartrecruit.match.dto.ApplyInboundSyncResult;

/** T221 审阅队列的业务入口。userId 一律由 Controller 从 token 解析后传入。 */
public interface ApplyQueueService {

    ApplyQueueSearchResult search(Long userId, String authorization, ApplyQueueSearchRequest request);

    /**
     * 列表。{@code source} 为空不过滤；否则只返回该来源（SEARCH / INBOUND）。
     * 排序：已评分在前、未评分沉底，其后 score DESC, created_at DESC。
     */
    ApplyQueuePage list(Long userId, String status, String batchId, String source, int page, int size);

    ApplyQueueStats stats(Long userId);

    /**
     * T230：调采集端拉「谁来找我」，落成 {@code source=INBOUND、status=PENDING} 的行。
     *
     * <p>同一会话幂等（岗位链接 / 合成键）；撞上已有行时只刷新最后一句与来源，不动审阅状态。
     * 采集端失败时抛异常且**一行都不写**。
     *
     * @param limit 最多看几条会话，1~20；null 取默认 10
     */
    ApplyInboundSyncResult syncInbound(Long userId, Integer limit);

    ApplyQueueView addJob(Long userId, Long jobId, Long resumeId);

    ApplyQueueView get(Long userId, Long id);

    ApplicationView track(Long userId, Long id, Long matchId);

    ApplyQueueView changeStatus(Long userId, Long id, ApplyQueueStatusRequest request);

    ApplyQueueDraftResponse draft(Long userId, String authorization, Long id, Long resumeId);

    ApplyQueueView updateGreeting(Long userId, Long id, ApplyQueueGreetingRequest request);

    /** 真实发送。service 内部强制校验 confirm=true，缺了就拒绝。 */
    ApplyQueueView send(Long userId, Long id, ApplyQueueSendRequest request);

    /**
     * T229 对账补记：把一条<b>已发送</b>的队列行落成投递记录（幂等，重复调用仍只有一条）。
     *
     * <p>给本单上线前就已经 SENT 的行、以及被人工对账改成 SENT 的行用 —— 它们没经过
     * {@link #send} 的自动落库。不碰采集端、不发任何东西；
     * 队列行不是 SENT（发送失败 / 还没发）一律拒绝，不产生投递记录。
     */
    AiLandingResult syncApplication(Long userId, Long id);
}
