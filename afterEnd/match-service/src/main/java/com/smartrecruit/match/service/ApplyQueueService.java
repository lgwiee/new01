package com.smartrecruit.match.service;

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

/** T221 审阅队列的业务入口。userId 一律由 Controller 从 token 解析后传入。 */
public interface ApplyQueueService {

    ApplyQueueSearchResult search(Long userId, String authorization, ApplyQueueSearchRequest request);

    ApplyQueuePage list(Long userId, String status, String batchId, int page, int size);

    ApplyQueueStats stats(Long userId);

    ApplyQueueView addJob(Long userId, Long jobId, Long resumeId);

    ApplyQueueView get(Long userId, Long id);

    ApplicationView track(Long userId, Long id, Long matchId);

    ApplyQueueView changeStatus(Long userId, Long id, ApplyQueueStatusRequest request);

    ApplyQueueDraftResponse draft(Long userId, String authorization, Long id, Long resumeId);

    ApplyQueueView updateGreeting(Long userId, Long id, ApplyQueueGreetingRequest request);

    /** 真实发送。service 内部强制校验 confirm=true，缺了就拒绝。 */
    ApplyQueueView send(Long userId, Long id, ApplyQueueSendRequest request);
}
