package com.smartrecruit.match.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.smartrecruit.common.enums.ApplicationSource;
import com.smartrecruit.common.enums.ApplicationStatus;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.dto.ApplicationCreateRequest;
import com.smartrecruit.match.dto.ApplicationHealthReport;
import com.smartrecruit.match.dto.ApplicationStatusUpdateRequest;
import com.smartrecruit.match.dto.ApplicationView;
import com.smartrecruit.match.idempotency.IdempotencyService;
import com.smartrecruit.match.service.ApplicationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 投递流水线接口（T16/P3）。
 *
 * <p>身份纪律：{@code userId} 一律从 Authorization 头解析，<b>不接受请求体里的 userId</b>。
 * 未登录直接返回 401（而不是用某个默认用户兜底 —— 那会让"没登录也能写数据"成为一个洞）。
 *
 * <p>这里不 try/catch 业务校验异常：项目已有的 {@code GlobalExceptionHandler}
 * 会把 {@code IllegalArgumentException} 转成 {@code code=400 + 原始消息}，
 * 状态迁移被拒的原因会原样送到前端。少一层手写 catch，少一处会漏掉的地方。
 */
@Slf4j
@RestController
@RequestMapping("/api/application")
@RequiredArgsConstructor
public class ApplicationController {

    private final ApplicationService applicationService;
    /** T215：POST /api/application 的请求幂等（带 requestId 才生效）。 */
    private final IdempotencyService idempotency;

    /**
     * 我的投递列表（列表页 + 看板数据源）。
     *
     * @param status 可选，按状态筛选；英文码或中文标签都认
     */
    @GetMapping
    public Result<List<ApplicationView>> list(
            @RequestParam(value = "status", required = false) String status,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = resolveUserId(authorization);
        if (userId == null) {
            return Result.error(ResultCode.UNAUTHORIZED);
        }
        return Result.success(applicationService.list(userId, status));
    }

    /**
     * 把岗位加进投递流水线（同岗位已存在会被拒）。
     *
     * <p><b>T215 幂等边界</b>：带 requestId 时，同一 (用户, requestId) 10 分钟内
     * 直接回放首次的 Result JSON，业务动作只执行一次；不带时一行代码都没多走 ——
     * 仍然直接调 service，保持 T215 之前的行为。
     *
     * <p>注意幂等包在<b>鉴权之后</b>：没登录的请求拿不到 userId，也就碰不到 Redis。
     */
    @PostMapping
    public Result<ApplicationView> create(
            @RequestBody ApplicationCreateRequest request,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = resolveUserId(authorization);
        if (userId == null) {
            return Result.error(ResultCode.UNAUTHORIZED);
        }
        return idempotency.execute(
                "application",
                userId,
                request == null ? null : request.getRequestId(),
                new TypeReference<Result<ApplicationView>>() { },
                () -> Result.success(applicationService.create(userId, request)));
    }

    @PostMapping("/track")
    public Result<ApplicationView> track(
            @RequestBody ApplicationCreateRequest request,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = resolveUserId(authorization);
        return userId == null ? Result.error(ResultCode.UNAUTHORIZED)
                : Result.success(applicationService.track(userId, request));
    }

    /**
     * 切换状态 —— 状态机校验在这里生效。
     *
     * <p>非法迁移（如"已拒绝 → 面试中"）返回 {@code code=400} 且 message 写明
     * "已拒绝 已是终态，不能再改成 面试中"，前端可以直接把这句话显示出来。
     */
    @PutMapping("/{applicationId}/status")
    public Result<ApplicationView> changeStatus(
            @PathVariable Long applicationId,
            @RequestBody ApplicationStatusUpdateRequest request,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = resolveUserId(authorization);
        if (userId == null) {
            return Result.error(ResultCode.UNAUTHORIZED);
        }
        return Result.success(applicationService.changeStatus(userId, applicationId, request));
    }

    /** 删除一条投递（只能删自己的）。 */
    @DeleteMapping("/{applicationId}")
    public Result<Void> delete(
            @PathVariable Long applicationId,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = resolveUserId(authorization);
        if (userId == null) {
            return Result.error(ResultCode.UNAUTHORIZED);
        }
        applicationService.delete(userId, applicationId);
        return Result.success(null);
    }

    /**
     * 流水线健康检查：同岗位重复投递 / 状态非法值 / 超 14 天无更新 / 时间线倒置。
     *
     * <p>只扫当前登录用户自己的数据 —— 这是一个"体检我的流水线"的接口，
     * 不该顺带把别人的数据问题也报出来。
     */
    @GetMapping("/health")
    public Result<ApplicationHealthReport> health(
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = resolveUserId(authorization);
        if (userId == null) {
            return Result.error(ResultCode.UNAUTHORIZED);
        }
        return Result.success(applicationService.health(userId));
    }

    /**
     * 状态与来源字典。
     *
     * <p>给前端下拉框和"可点哪些按钮"用。之所以要它：状态机的定义只在
     * {@code ApplicationStatus} 一处，前端拿这份数据渲染，就不会出现
     * "前端以为已拒绝还能改面试中"这种两边不一致。
     */
    @GetMapping("/options")
    public Result<Map<String, Object>> options() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("statuses", ApplicationStatus.options());
        // T229：手动"补记岗位"的下拉不含 AI —— 那个来源只由 AI 找岗发送成功后自动写入。
        // 与 ApplicationServiceImpl#resolveSource 的拒绝是同一条规则的两端（下拉不出现 + 接口直接拒）。
        data.put("sources", ApplicationSource.manualOptions());
        data.put("staleThresholdDays", 14);
        return Result.success(data);
    }

    private Long resolveUserId(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return null;
        }
        String token = authorization;
        if (token.startsWith(JwtUtils.TOKEN_PREFIX)) {
            token = token.substring(JwtUtils.TOKEN_PREFIX.length());
        }
        try {
            return JwtUtils.getUserId(token);
        } catch (Exception e) {
            log.warn("解析 Authorization 失败：{}", e.getMessage());
            return null;
        }
    }
}
