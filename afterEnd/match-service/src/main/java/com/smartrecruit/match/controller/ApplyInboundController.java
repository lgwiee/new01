package com.smartrecruit.match.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.client.CollectorApplyClient;
import com.smartrecruit.match.dto.ApplyInboundSyncResult;
import com.smartrecruit.match.service.ApplyQueueService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * T230：主动找上门的会话（INBOUND）同步入口。
 *
 * <p>路径是 {@code /api/apply/inbound/sync}，不在 {@link ApplyQueueController} 的
 * {@code /api/apply/queue} 前缀下，所以单独一个类；网关 {@code /api/apply/**} → match-service
 * 的既有路由已经覆盖，网关零改动。
 *
 * <p><b>这个接口只读采集端、只写队列表</b>：它会让采集端去 BOSS 逐个打开"谁找过我"的会话
 * （每条约 1~2 秒），**不发送任何消息**。回复仍然只有一条路 ——
 * {@code POST /api/apply/queue/{id}/send}，且必须先通过、再逐条确认（T222/T228 的闸门原样沿用）。
 *
 * <p><b>身份纪律</b>：与队列其余接口一致，userId 只从 Authorization 解析，不收请求体。
 */
@Slf4j
@RestController
@RequestMapping("/api/apply/inbound")
@RequiredArgsConstructor
public class ApplyInboundController {

    private final ApplyQueueService applyQueueService;

    /**
     * 拉一次「谁来找我」并落库。{@code limit} 可选（1~20，默认 10）。
     *
     * <p>采集端没启动 / 读会话失败时：service 抛异常，这里不接 —— 由全局异常处理回业务错误码，
     * 库里一行都不写，前端据 message 提示"采集端未就绪"而不是显示"没有新会话"。
     */
    @PostMapping("/sync")
    public Result<ApplyInboundSyncResult> sync(
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        try {
            return Result.success(applyQueueService.syncInbound(userId, limit));
        } catch (CollectorApplyClient.CollectorRejectedException e) {
            // 401（令牌）/ 403（浏览器登录的 BOSS 账号与本站用户不匹配）原样回给前端：
            // 这是"谁无权"，不是"服务坏了"。用户看到的是"当前账号未绑定招聘账号"这类可操作提示。
            return Result.error(e.getStatus(), e.getMessage());
        }
    }
}
