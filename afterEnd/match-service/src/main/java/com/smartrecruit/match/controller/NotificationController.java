package com.smartrecruit.match.controller;

import com.smartrecruit.common.enums.NotificationType;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.dto.NotificationPageView;
import com.smartrecruit.match.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 站内通知接口（T67 §C）。
 *
 * <p><b>身份纪律（本次最关键的一条）</b>：{@code userId} <b>一律从 token 解析</b>，
 * 任何接口都不接受请求体或查询串里的 {@code userId}。通知是"给谁看的"这件事，
 * 只能由"你是谁"决定 —— 否则 A 就能读到 B 的通知（谁投了哪家公司、卡了多久）。
 * 未登录一律 401，不用默认用户兜底。
 *
 * <p><b>越权返回 404 而不是 403</b>：标记已读时，"这条通知不存在"与"存在但不是你的"
 * 返回<b>同一个</b> 404 文案 —— 否则拿 403 与 404 的差别一探，就能枚举出别人有哪些通知。
 * 这与之前修匹配接口时的口径一致（不泄露存在性）。
 */
@Slf4j
@RestController
@RequestMapping("/api/notification")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;

    /**
     * 我的通知列表（分页 + 未读数）。
     *
     * <p>响应里的 {@code unreadCount} 是**全部**未读数，铃铛徽标与列表页共用它。
     *
     * <p>进入这个接口会先对该用户跑一次幂等生成（见 {@code NotificationService} 类注释），
     * 所以"生成"这件事在验收时不必等定时任务 —— 但也不依赖它，两者都会跑。
     */
    @GetMapping
    public Result<NotificationPageView> list(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "10") int size,
            @RequestParam(value = "category", defaultValue = "all") String category,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        return Result.success(notificationService.list(userId, page, size, category));
    }

    /**
     * 未读数（铃铛徽标专用）。
     *
     * <p>单独开一个接口而不是让前端拉一页列表去数：徽标挂在每一个页面上，
     * 它只需要一个整数。
     */
    @GetMapping("/unread-count")
    public Result<Map<String, Object>> unreadCount(
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("unreadCount", notificationService.unreadCount(userId));
        // T193：附加字段，不改动原有 unreadCount 语义（旧调用方按原字段读，行为不变）。
        // 管理端「待核实」角标用它；普通用户没有 PENDING 行，天然为 0。
        data.put("reportTodoCount", notificationService.unreadCountByType(
                userId, NotificationType.JOB_REPORT_PENDING.getCode()));
        return Result.success(data);
    }

    /**
     * 标记单条已读。
     *
     * <p>不存在 / 不属于当前用户 → 同一个 404（理由见类注释）；
     * 已经读过再点 → 成功（幂等），不报错。
     */
    @PutMapping("/{id}/read")
    public Result<Void> markRead(
            @PathVariable Long id,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        boolean ok = notificationService.markRead(userId, id);
        if (!ok) {
            return Result.error(ResultCode.NOT_FOUND.getCode(), "通知不存在或不属于当前用户");
        }
        return Result.success(null);
    }

    /**
     * 全部标记已读。
     *
     * @return {@code data} = 本次实际从未读变已读的条数（0 表示本来就没有未读）
     */
    @PutMapping("/read-all")
    public Result<Map<String, Object>> markAllRead(
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        int changed = notificationService.markAllRead(userId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("markedCount", changed);
        // 回一个"操作后"的未读数，让前端不必再补一次查询就能把徽标归零。
        data.put("unreadCount", notificationService.unreadCount(userId));
        return Result.success(data);
    }

    /**
     * T193：把某一类型一次标为已读（管理员打开「标注核实」队列时清掉待办角标）。
     *
     * <p>只放开 {@code JOB_REPORT_PENDING} 一种：这个端点是给"查看待办"这个动作用的，
     * 不该变成一个能按任意类型批量抹掉自己通知的通用开关。
     */
    @PutMapping("/read-by-type")
    public Result<Map<String, Object>> markReadByType(
            @RequestParam String type,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        if (!NotificationType.JOB_REPORT_PENDING.getCode().equals(type)) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), "不支持按该类型标记已读");
        }
        int changed = notificationService.markReadByType(userId, type);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("markedCount", changed);
        data.put("unreadCount", notificationService.unreadCount(userId));
        data.put("reportTodoCount", notificationService.unreadCountByType(userId, type));
        return Result.success(data);
    }

    /**
     * T193：首页「更新公告」横幅的数据源（未读且有效的公告）。
     *
     * <p>关闭横幅请调 {@code PUT /api/notification/{id}/read} —— 已读写在服务端，
     * 换设备、清 localStorage 都不会让关掉的公告又弹回来。
     * 撤回 / 过期的公告由 SQL 直接过滤，这里返回空数组，前端整块不渲染。
     */
    @GetMapping("/announcements/unread")
    public Result<List<Map<String, Object>>> unreadAnnouncements(
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        return Result.success(notificationService.unreadAnnouncements(userId));
    }

    /** 通知类型字典（前端做分类筛选与中文标签用；新类型的 label 由 common 统一给出）。 */
    @GetMapping("/options")
    public Result<Map<String, Object>> options(
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("types", NotificationType.options());
        data.put("staleThresholdDays", com.smartrecruit.match.service.impl.ApplicationServiceImpl.STALE_THRESHOLD_DAYS);
        return Result.success(data);
    }
}
