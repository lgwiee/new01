package com.smartrecruit.match.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.dto.FeedbackRequest;
import com.smartrecruit.match.service.FeedbackService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 问题反馈接口（T78 ②）。
 *
 * <p><b>身份纪律同通知接口</b>：提交者一律从 token 解析，请求体里没有 userId。
 * 匿名请求由 {@code LoginRequiredAuthFilter}（匹配 {@code /api/**}）在过滤器层
 * 以真 HTTP 401 挡掉 —— 本类里再判一次 null 只是第二道保险。
 *
 * <p><b>它为什么不挂在 {@code /api/notification} 下</b>：那是"读我的通知"的域，
 * 而这是"提交一件事"。网关侧为此新增了一条 {@code /api/feedback/**} 路由
 * （见 gateway {@code RouteConfig}），与既有的 8 条业务路由同构。
 */
@Slf4j
@RestController
@RequestMapping("/api/feedback")
@RequiredArgsConstructor
public class FeedbackController {

    private final FeedbackService feedbackService;

    /**
     * 提交一条问题反馈，写入所有可接收管理员的站内通知。
     *
     * <p>响应里的 {@code notified} 是"实际写入了几条通知"（= 管理员数）——
     * 把它回给前端是为了让"提交成功"这句话有据可查，而不是一个恒定的 true。
     */
    @PostMapping
    public Result<Map<String, Object>> submit(
            @RequestBody FeedbackRequest request,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        // 昵称也取自 token（JwtUtils.getUsername），不为一个标题再打一次 user-service。
        String token = TokenAuth.resolveToken(authorization);
        String username = token == null ? null : JwtUtils.getUsername(token);

        int notified = feedbackService.submit(request, userId, username);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("notified", notified);
        data.put("notice", "反馈已收到，管理员会在站内通知里看到它。");
        return Result.success(data);
    }
}
