package com.smartrecruit.match.controller;

import com.smartrecruit.common.audit.annotation.AuditAction;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.dto.AnnouncementRequest;
import com.smartrecruit.match.dto.AnnouncementView;
import com.smartrecruit.match.service.AnnouncementService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * 管理端「通知发放」接口（T193 §C）。
 *
 * <p><b>整个 /api/notification/admin/** 前缀在 {@code match-service/SecurityConfig} 里登记为
 * admin-only</b>（无 token → 401，role≠1 → 403），与 admin-service 的 /api/admin/** 同一把锁。
 * 这里仍然从 token 解析 {@code adminId} 写进 created_by / revoked_by：
 * 过滤器只回答"能不能进"，操作人身份不能由请求体给。
 *
 * <p>网关的 {@code /api/notification/**} 早已路由到 match-service（RouteConfig），
 * 所以这套接口不需要改网关配置。
 */
@Slf4j
@RestController
@RequestMapping("/api/notification/admin")
@RequiredArgsConstructor
public class AnnouncementAdminController {

    private final AnnouncementService announcementService;

    /** 「指定用户」下拉：id / username / role。 */
    @GetMapping("/users")
    public Result<List<Map<String, Object>>> users() {
        return Result.success(announcementService.userOptions());
    }

    /**
     * 只算人数，不落库。前端二次确认框显示的就是这个数。
     *
     * <p>它和真正的 create 走同一个 {@code resolveRecipients}，
     * 所以"确认时说 55 人、发完变 53 人"这种事不会发生（除非两次请求之间账号真的变了）。
     */
    @PostMapping("/announcements/preview")
    public Result<Map<String, Object>> preview(@RequestBody(required = false) AnnouncementRequest body) {
        try {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("recipientCount", announcementService.preview(body));
            return Result.success(data);
        } catch (IllegalArgumentException e) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), e.getMessage());
        }
    }

    /** 创建公告（sendNow=true 立即发放；false 只存成 SCHEDULED，绝不自动群发）。 */
    @PostMapping("/announcements")
    public Result<AnnouncementView> create(
            @RequestBody(required = false) AnnouncementRequest body,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long adminId = TokenAuth.userId(authorization);
        if (adminId == null) {
            return TokenAuth.unauthorized();
        }
        try {
            return Result.success(announcementService.create(body, adminId));
        } catch (IllegalArgumentException e) {
            return badRequest(e.getMessage());
        }
    }

    /** 公告档案列表（新在前）。 */
    @GetMapping("/announcements")
    public Result<List<AnnouncementView>> list() {
        return Result.success(announcementService.list());
    }

    /** 定时未发的公告，由管理员手动点「立即发送」。 */
    @AuditAction(action = "ANNOUNCEMENT_SEND", level = "D", target = "ANNOUNCEMENT", targetIdParam = "id")
    @PostMapping("/announcements/{id}/send")
    public Result<AnnouncementView> send(
            @PathVariable Long id,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long adminId = TokenAuth.userId(authorization);
        if (adminId == null) {
            return TokenAuth.unauthorized();
        }
        try {
            return Result.success(announcementService.send(id, adminId));
        } catch (IllegalArgumentException e) {
            return badRequest(e.getMessage());
        } catch (NoSuchElementException e) {
            return Result.error(ResultCode.NOT_FOUND.getCode(), e.getMessage());
        }
    }

    /** 撤回：只置状态，读取侧统一过滤，用户端不再显示。 */
    @AuditAction(action = "ANNOUNCEMENT_REVOKE", level = "D", target = "ANNOUNCEMENT", targetIdParam = "id")
    @PostMapping("/announcements/{id}/revoke")
    public Result<AnnouncementView> revoke(
            @PathVariable Long id,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long adminId = TokenAuth.userId(authorization);
        if (adminId == null) {
            return TokenAuth.unauthorized();
        }
        try {
            return Result.success(announcementService.revoke(id, adminId));
        } catch (IllegalArgumentException e) {
            return badRequest(e.getMessage());
        } catch (NoSuchElementException e) {
            return Result.error(ResultCode.NOT_FOUND.getCode(), e.getMessage());
        }
    }

    private static Result<AnnouncementView> badRequest(String message) {
        return Result.error(ResultCode.BAD_REQUEST.getCode(), message);
    }
}
