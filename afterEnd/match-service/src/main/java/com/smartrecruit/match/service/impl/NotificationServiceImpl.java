package com.smartrecruit.match.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.common.enums.ApplicationStatus;
import com.smartrecruit.common.enums.NotificationType;
import com.smartrecruit.match.dto.NotificationPageView;
import com.smartrecruit.match.entity.Application;
import com.smartrecruit.match.entity.Notification;
import com.smartrecruit.match.mapper.ApplicationMapper;
import com.smartrecruit.match.mapper.NotificationMapper;
import com.smartrecruit.match.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 站内通知实现（T67 §C）。
 *
 * <p><b>生成什么</b>：当前只有一类 —— "投递超过 14 天没有更新"。
 * 它的判据与"投递流水线体检"的第 3 段<b>完全同源</b>：
 *
 * <ul>
 *   <li>阈值直接引用 {@link ApplicationServiceImpl#STALE_THRESHOLD_DAYS}，
 *       <b>绝不在这里再写一个 14</b> —— 两处各写一个数字，迟早会出现"体检说卡了、
 *       通知不提醒"或者反过来，而那种不一致在页面上只是"感觉哪里不对"，很难查；</li>
 *   <li>终态判定走 {@link ApplicationStatus#isTerminal()}，同样只有一处定义
 *       （拿到 offer 或已被拒绝的记录不该再被催）；</li>
 *   <li>状态码本身非法（库里是个乱值）的行由体检单独报，这里跳过 —— 一个 bug 只报一次。</li>
 * </ul>
 *
 * <p><b>幂等怎么保证</b>：调用 {@link NotificationMapper#insertIfAbsent}，
 * 由 {@code (user_id, type, biz_type, biz_id)} 唯一键在数据库层兜住。
 * 这里没有任何"先查有没有、再插入"的代码 —— 定时线程与用户请求是并发的，
 * 先查后插在并发下会漏，而漏的表现正好就是重复提醒。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationServiceImpl implements NotificationService {

    /** 前端不传 size 时的默认每页条数。 */
    private static final int DEFAULT_PAGE_SIZE = 10;

    /** 每页上限，防止"一句话把通知全拉走"。 */
    private static final int MAX_PAGE_SIZE = 50;

    private static final int TITLE_MAX = 120;
    private static final int CONTENT_MAX = 500;

    private final NotificationMapper notificationMapper;
    /** 投递流水线的数据访问。通知的"事由"就是投递，直接读同一张表，不再跨服务绕一圈。 */
    private final ApplicationMapper applicationMapper;

    // ============================ 读 ============================

    @Override
    public NotificationPageView list(Long userId, int page, int size, String category) {
        // 惰性兜底生成：保证"用户当下看到的未读数就是实情"。幂等，重复调用不会重复插。
        generateForUser(userId);

        long pageNo = page < 1 ? 1 : page;
        long pageSize = size <= 0 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);

        LambdaQueryWrapper<Notification> wrapper = new LambdaQueryWrapper<>();
        // user_id 条件写在 SQL 里，不靠上层"记得过滤"—— 越权防线尽量贴近数据。
        wrapper.eq(Notification::getUserId, userId)
                // T193：撤回 / 未发出 / 未生效 / 已过期的公告不进列表。
                // 条件只在 type=ADMIN_ANNOUNCEMENT 时起作用，旧 5 种类型恒为 true。
                .and(q -> q.ne(Notification::getType, NotificationType.ADMIN_ANNOUNCEMENT.getCode())
                        .or().notInSql(Notification::getBizId, NotificationMapper.INVALID_ANNOUNCEMENT_IDS))
                .orderByDesc(Notification::getCreatedAt)
                .orderByDesc(Notification::getId);

        // 分类在服务端过滤：前端自己切一页数据会让 total/pages 变成"这一页的数"，
        // 分页器就会算错。category=all 时不过滤。
        List<String> bizTypes = bizTypesOf(category);
        if (bizTypes != null) {
            wrapper.in(Notification::getBizType, bizTypes);
        }

        Page<Notification> result = notificationMapper.selectPage(new Page<>(pageNo, pageSize), wrapper);

        NotificationPageView view = new NotificationPageView();
        view.setRecords(result.getRecords() == null ? new ArrayList<>() : result.getRecords());
        view.setTotal(result.getTotal());
        view.setPage(result.getCurrent());
        view.setSize(result.getSize());
        view.setPages(result.getPages());
        // 未读数取"全部未读"，不是"当前页未读"；与铃铛徽标同源，两处永远一致。
        view.setUnreadCount(notificationMapper.countUnread(userId));
        view.setUnreadByCategory(unreadByCategory(userId));
        return view;
    }

    @Override
    public long unreadCount(Long userId) {
        // 同样先兜底生成：铃铛是"推送面"，它显示 0 就等于告诉用户"没事"，不能因为
        // 定时任务还没跑到就说谎。
        generateForUser(userId);
        return notificationMapper.countUnread(userId);
    }

    @Override
    public long unreadCountByType(Long userId, String type) {
        return notificationMapper.countUnreadByType(userId, type);
    }

    @Override
    public int markReadByType(Long userId, String type) {
        return notificationMapper.markReadByType(userId, type);
    }

    @Override
    public List<Map<String, Object>> unreadAnnouncements(Long userId) {
        List<Map<String, Object>> rows = notificationMapper.selectUnreadAnnouncements(userId);
        return rows == null ? new ArrayList<>() : rows;
    }

    // ============================ 生成 ============================

    @Override
    public int generateForUser(Long userId) {
        if (userId == null) {
            return 0;
        }
        List<Application> rows = applicationMapper.selectAllByUserId(userId);
        if (rows == null || rows.isEmpty()) {
            return 0;
        }

        LocalDateTime now = LocalDateTime.now();
        // 岗位标题在同一个用户的多条投递里会重复出现，按 jobId 缓存，避免同一个标题查两次库。
        Map<Long, String> titleCache = new HashMap<>();

        int created = 0;
        for (Application row : rows) {
            if (!isStale(row, now)) {
                continue;
            }
            ApplicationStatus status = ApplicationStatus.of(row.getStatus());
            String jobTitle = titleCache.computeIfAbsent(row.getJobId(), this::jobTitleOf);
            long days = daysSinceLastUpdate(row, now);

            Notification notification = new Notification();
            notification.setUserId(userId);
            notification.setType(NotificationType.APPLICATION_STALE.getCode());
            notification.setBizType(NotificationType.APPLICATION_STALE.getBizType());
            notification.setBizId(row.getId());
            notification.setTitle(truncate("投递「" + jobTitle + "」已 " + days + " 天无进展", TITLE_MAX));
            notification.setContent(truncate(
                    "你在「" + jobTitle + "」这条投递上已经 " + days + " 天没有更新了（当前状态："
                            + (status == null ? row.getStatus() : status.getLabel())
                            + "）。建议主动联系 HR 跟进，或者把它标记为「已忽略」，别让它一直悬着。",
                    CONTENT_MAX));

            // 幂等由唯一键保证：命中重复时返回 0，不会多出一条。
            created += notificationMapper.insertIfAbsent(notification);
        }

        if (created > 0) {
            log.info("生成站内通知：userId={} 新增 {} 条（APPLICATION_STALE）", userId, created);
        }
        return created;
    }

    @Override
    public int generateForAllUsers() {
        List<Long> userIds = notificationMapper.selectUserIdsWithApplications();
        if (userIds == null || userIds.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (Long userId : userIds) {
            try {
                total += generateForUser(userId);
            } catch (Exception e) {
                // 单个用户失败不能让整轮扫描中断 —— 否则排在他后面的所有用户都收不到提醒，
                // 而失败原因只会在日志里出现一次，很难归因到"某人某条数据有问题"。
                log.error("生成通知失败，本轮跳过该用户继续：userId={}", userId, e);
            }
        }
        return total;
    }

    // ============================ 已读 ============================

    @Override
    public boolean markRead(Long userId, Long notificationId) {
        if (notificationId == null) {
            return false;
        }
        Notification notification = notificationMapper.selectById(notificationId);
        if (notification == null || !Objects.equals(notification.getUserId(), userId)) {
            // "不存在"与"不是你的"合并成同一个返回值：调用方回同一个错误，
            // 于是没法拿 id 去逐个试、探测别人的通知是否存在。
            return false;
        }
        // 已经读过时影响 0 行，属正常（幂等）；返回 true 表示"这条现在确定是已读的"。
        notificationMapper.markRead(notificationId, userId);
        return true;
    }

    @Override
    public int markAllRead(Long userId) {
        return notificationMapper.markAllRead(userId);
    }

    // ============================ 内部工具 ============================

    /**
     * T193：分类 Tab → biz_type 列表。返回 null 表示"全部"，不加过滤条件。
     *
     * <p>JOB_SUBMIT（岗位投稿）归到「投递」：对用户来说它和投递一样是"我投出去的东西"；
     * FEEDBACK_SUBMITTED 是发给管理员的，用户端本来就不会有，不单独占一个 Tab，
     * 它只会出现在「全部」里。
     */
    private static List<String> bizTypesOf(String category) {
        if (category == null) {
            return null;
        }
        return switch (category.trim().toLowerCase()) {
            case "application" -> List.of("APPLICATION", "JOB_SUBMIT");
            case "report" -> List.of("JOB_REPORT");
            case "announcement" -> List.of("ANNOUNCEMENT");
            default -> null;
        };
    }

    private static String categoryOf(String bizType) {
        return switch (bizType == null ? "" : bizType) {
            case "APPLICATION", "JOB_SUBMIT" -> "application";
            case "JOB_REPORT" -> "report";
            case "ANNOUNCEMENT" -> "announcement";
            default -> null;
        };
    }

    /** Tab 红点：按 biz_type 归并未读数，口径与 countUnread 完全相同（同一段过滤 SQL）。 */
    private Map<String, Long> unreadByCategory(Long userId) {
        Map<String, Long> result = new LinkedHashMap<>();
        result.put("application", 0L);
        result.put("report", 0L);
        result.put("announcement", 0L);
        List<Map<String, Object>> rows = notificationMapper.selectUnreadGrouped(userId);
        if (rows == null) {
            return result;
        }
        for (Map<String, Object> row : rows) {
            Object count = valueOf(row, "c");
            String key = categoryOf(String.valueOf(valueOf(row, "bizType")));
            if (key != null && count instanceof Number n) {
                result.merge(key, n.longValue(), Long::sum);
            }
        }
        return result;
    }

    /** MySQL 别名在不同驱动/配置下可能被改写大小写，做一次忽略大小写的兜底查找。 */
    private static Object valueOf(Map<String, Object> row, String key) {
        if (row == null) {
            return null;
        }
        Object value = row.get(key);
        if (value == null) {
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(key)) {
                    return entry.getValue();
                }
            }
        }
        return value;
    }

    /**
     * 是否"卡住了"（与投递体检第 3 段同一判据）。
     *
     * <p>非终态 + 距最后一次状态变更超过 {@link ApplicationServiceImpl#STALE_THRESHOLD_DAYS} 天。
     * 阈值为"超过"而非"达到"：体检那边写的是 {@code days <= 阈值 就跳过}，
     * 这里必须保持一致，否则同一批数据在体检里算卡住、在通知里算没卡住。
     */
    private static boolean isStale(Application row, LocalDateTime now) {
        ApplicationStatus status = ApplicationStatus.of(row.getStatus());
        if (status == null) {
            return false;
        }
        if (status.isTerminal()) {
            return false;
        }
        return daysSinceLastUpdate(row, now) > ApplicationServiceImpl.STALE_THRESHOLD_DAYS;
    }

    /**
     * 距"最后一次状态变更"过了多少天。
     *
     * <p>取 {@code statusChangedAt}，为空才回退到 {@code createdAt} ——
     * 与体检实现一致。注意不要用 {@code updatedAt}：改个备注也会动它，
     * "卡了多久"会被一次无关的编辑重置。
     */
    private static long daysSinceLastUpdate(Application row, LocalDateTime now) {
        LocalDateTime changedAt = row.getStatusChangedAt() != null
                ? row.getStatusChangedAt() : row.getCreatedAt();
        if (changedAt == null) {
            return 0;
        }
        return Math.max(0, ChronoUnit.DAYS.between(changedAt, now));
    }

    /** 岗位标题；拿不到就给空串，不让一条取不到标题的记录把整轮生成打断。 */
    private String jobTitleOf(Long jobId) {
        if (jobId == null) {
            return "";
        }
        String title = applicationMapper.selectJobTitle(jobId);
        return title == null ? "" : title;
    }

    /**
     * 按列宽截断。
     *
     * <p>为什么需要它：库里的 {@code title} / {@code content} 是有长度的，
     * 而岗位标题来自采集数据、长度不可控；MySQL 默认是严格模式，
     * 超长会直接抛错 —— 那会导致<b>一条标题特别长的投递让整个用户的提醒都生成不出来</b>。
     * 截断后再存，最坏情况只是文案末尾少几个字。
     */
    private static String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max - 1) + "…";
    }
}
