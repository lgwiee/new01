package com.smartrecruit.match.service.impl;

import com.smartrecruit.match.dto.AnnouncementRequest;
import com.smartrecruit.match.dto.AnnouncementView;
import com.smartrecruit.match.entity.Announcement;
import com.smartrecruit.match.mapper.AnnouncementMapper;
import com.smartrecruit.match.mapper.NotificationMapper;
import com.smartrecruit.match.service.AnnouncementService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 公告发放实现（T193 §C）。
 *
 * <p><b>一条公告 = announcement 一行 + notification N 行</b>。N 行用
 * {@link NotificationMapper#insertAnnouncement} 写入，幂等由
 * {@code uk_notify_idem (user_id, type, biz_type, biz_id)} 保证：
 * 重复点「立即发送」不会给用户刷第二遍。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AnnouncementServiceImpl implements AnnouncementService {

    private static final int TITLE_MAX = 120;
    private static final int CONTENT_MAX = 500;

    private final AnnouncementMapper announcementMapper;
    private final NotificationMapper notificationMapper;

    @Override
    public long preview(AnnouncementRequest request) {
        return resolveRecipients(request).size();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AnnouncementView create(AnnouncementRequest request, Long adminId) {
        validate(request);
        List<Long> recipients = resolveRecipients(request);
        if (recipients.isEmpty()) {
            throw new IllegalArgumentException("该范围内没有接收人，请调整发送范围");
        }
        boolean sendNow = !Boolean.FALSE.equals(request.getSendNow());

        Announcement entity = new Announcement();
        entity.setScope(request.getScope().trim().toUpperCase());
        entity.setScopeValue(scopeValueOf(request));
        entity.setTitle(truncate(request.getTitle(), TITLE_MAX));
        entity.setContent(truncate(request.getContent(), CONTENT_MAX));
        entity.setLinkUrl(normalizeLink(request.getLinkUrl()));
        entity.setValidFrom(request.getValidFrom());
        entity.setValidTo(request.getValidTo());
        entity.setStatus(sendNow ? "SENT" : "SCHEDULED");
        entity.setScheduledAt(sendNow ? null : request.getScheduledAt());
        entity.setRecipientCount(recipients.size());
        entity.setDeliveredCount(0);
        entity.setCreatedBy(adminId);
        entity.setCreatedAt(LocalDateTime.now());
        announcementMapper.insert(entity);

        if (sendNow) {
            int delivered = deliver(entity, recipients);
            entity.setDeliveredCount(delivered);
            entity.setSentAt(LocalDateTime.now());
            announcementMapper.updateById(entity);
        }
        log.info("[T193] 公告创建：id={}, scope={}, recipients={}, delivered={}, status={}, by={}",
                entity.getId(), entity.getScope(), recipients.size(),
                entity.getDeliveredCount(), entity.getStatus(), adminId);

        return toView(entity);
    }

    @Override
    public List<AnnouncementView> list() {
        List<Announcement> rows = announcementMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Announcement>()
                        .orderByDesc(Announcement::getId));
        List<AnnouncementView> views = new ArrayList<>();
        for (Announcement row : rows) {
            AnnouncementView view = toView(row);
            // 实时查一次落库行数：撤回前后它都不变，正好用来证明"撤回是标记失效、不是删数据"。
            view.setDeliveredCount((int) announcementMapper.countDelivered(row.getId()));
            views.add(view);
        }
        return views;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AnnouncementView send(Long id, Long adminId) {
        Announcement entity = require(id);
        if (!"SCHEDULED".equals(entity.getStatus())) {
            throw new IllegalArgumentException("只有「定时未发」的公告能点立即发送（当前状态：" + entity.getStatus() + "）");
        }
        AnnouncementRequest request = requestFrom(entity);
        List<Long> recipients = resolveRecipients(request);
        if (recipients.isEmpty()) {
            throw new IllegalArgumentException("该范围内现在没有接收人，公告未发出");
        }
        int delivered = deliver(entity, recipients);
        entity.setStatus("SENT");
        entity.setRecipientCount(recipients.size());
        entity.setDeliveredCount(delivered);
        entity.setSentAt(LocalDateTime.now());
        announcementMapper.updateById(entity);
        log.info("[T193] 定时公告手动发出：id={}, recipients={}, delivered={}, by={}",
                id, recipients.size(), delivered, adminId);
        return toView(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AnnouncementView revoke(Long id, Long adminId) {
        Announcement entity = require(id);
        String previousStatus = entity.getStatus();
        if ("REVOKED".equals(previousStatus)) {
            throw new IllegalArgumentException("该公告已经撤回过了");
        }
        entity.setStatus("REVOKED");
        entity.setRevokedAt(LocalDateTime.now());
        entity.setRevokedBy(adminId);
        announcementMapper.updateById(entity);
        // 只改这一行。notification 行保留作历史，读取侧按 status <> 'SENT' 过滤掉。
        log.info("[T193] 公告撤回：id={}, 原状态={}, by={}，落库 {} 行通知保留但不再显示",
                id, previousStatus, adminId, entity.getDeliveredCount());
        return toView(entity);
    }

    @Override
    public List<Map<String, Object>> userOptions() {
        return announcementMapper.selectUserOptions();
    }

    // ==================== 内部 ====================

    /** 把公告展开成每个接收者一行。返回真正新增的行数（幂等命中算 0）。 */
    private int deliver(Announcement entity, List<Long> recipients) {
        int delivered = 0;
        for (Long userId : recipients) {
            delivered += notificationMapper.insertAnnouncement(userId, entity.getId(),
                    entity.getTitle(), entity.getContent(), entity.getLinkUrl());
        }
        return delivered;
    }

    private Announcement require(Long id) {
        Announcement entity = id == null ? null : announcementMapper.selectById(id);
        if (entity == null) {
            throw new NoSuchElementException("公告不存在");
        }
        return entity;
    }

    /** 定时公告"立即发送"时，把档案里的范围还原成一份请求体，重新解析名单。 */
    private static AnnouncementRequest requestFrom(Announcement entity) {
        AnnouncementRequest request = new AnnouncementRequest();
        request.setScope(entity.getScope());
        if ("ROLE".equals(entity.getScope())) {
            request.setRole(entity.getScopeValue());
        } else if ("USERS".equals(entity.getScope())) {
            request.setUserIds(splitIds(entity.getScopeValue()));
        }
        return request;
    }

    private static List<Long> splitIds(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<Long> ids = new ArrayList<>();
        for (String part : raw.split(",")) {
            try {
                ids.add(Long.valueOf(part.trim()));
            } catch (NumberFormatException ignored) {
                // 档案里混进脏值就跳过，不让一条坏记录挡住整次发放
            }
        }
        return ids;
    }

    /**
     * 按范围解析接收人。名单来自 {@code sys_user} 实表，不存在的前端传的 id 会被自然过滤掉。
     * 用 LinkedHashSet 去重并保持 id 顺序，便于"接收人数"与实际写入行数逐一对账。
     */
    private List<Long> resolveRecipients(AnnouncementRequest request) {
        String scope = request == null || request.getScope() == null
                ? "" : request.getScope().trim().toUpperCase();
        List<Map<String, Object>> users = announcementMapper.selectUserOptions();
        Set<Long> ids = new LinkedHashSet<>();
        if (users == null) {
            return List.of();
        }
        if ("USERS".equals(scope)) {
            Set<Long> wanted = request.getUserIds() == null ? Set.of()
                    : new LinkedHashSet<>(request.getUserIds());
            for (Map<String, Object> user : users) {
                Long id = asLong(user.get("id"));
                if (id != null && wanted.contains(id)) {
                    ids.add(id);
                }
            }
            return new ArrayList<>(ids);
        }
        for (Map<String, Object> user : users) {
            Long id = asLong(user.get("id"));
            if (id == null) {
                continue;
            }
            if ("ALL".equals(scope)
                    || ("ROLE".equals(scope) && request.getRole() != null
                        && request.getRole().equals(String.valueOf(user.get("role"))))) {
                ids.add(id);
            }
        }
        return new ArrayList<>(ids);
    }

    private static void validate(AnnouncementRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        String scope = request.getScope() == null ? "" : request.getScope().trim().toUpperCase();
        if (!List.of("ALL", "ROLE", "USERS").contains(scope)) {
            throw new IllegalArgumentException("发送范围只能是 ALL / ROLE / USERS");
        }
        if ("ROLE".equals(scope) && (request.getRole() == null || request.getRole().isBlank())) {
            throw new IllegalArgumentException("按角色发放时必须指定角色");
        }
        if ("USERS".equals(scope)
                && (request.getUserIds() == null || request.getUserIds().isEmpty())) {
            throw new IllegalArgumentException("指定用户发放时至少要选一个用户");
        }
        if (request.getTitle() == null || request.getTitle().isBlank()) {
            throw new IllegalArgumentException("标题不能为空");
        }
        if (request.getContent() == null || request.getContent().isBlank()) {
            throw new IllegalArgumentException("正文不能为空");
        }
        if (request.getValidFrom() != null && request.getValidTo() != null
                && request.getValidFrom().isAfter(request.getValidTo())) {
            throw new IllegalArgumentException("生效开始时间不能晚于结束时间");
        }
        // 链接在这里就校验，避免一条公告变成站外跳转入口
        normalizeLink(request.getLinkUrl());
    }

    /**
     * 只接受站内相对路径：以单个 "/" 开头、不含 "://"、不含反斜杠。
     * 空值返回 null（不跳转）。
     */
    private static String normalizeLink(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String link = raw.trim();
        if (!link.startsWith("/") || link.startsWith("//")
                || link.contains("://") || link.contains("\\")) {
            throw new IllegalArgumentException("跳转链接只能填站内相对路径（如 /seeker/jobs?open=318）");
        }
        return link.length() > 255 ? link.substring(0, 255) : link;
    }

    private static String scopeValueOf(AnnouncementRequest request) {
        String scope = request.getScope().trim().toUpperCase();
        return switch (scope) {
            case "ROLE" -> request.getRole().trim();
            case "USERS" -> request.getUserIds().stream()
                    .map(String::valueOf).collect(Collectors.joining(","));
            default -> null;
        };
    }

    private static Long asLong(Object value) {
        return value instanceof Number n ? n.longValue() : null;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private static AnnouncementView toView(Announcement entity) {
        AnnouncementView view = new AnnouncementView();
        view.setId(entity.getId());
        view.setScope(entity.getScope());
        view.setScopeLabel(switch (entity.getScope() == null ? "" : entity.getScope()) {
            case "ALL" -> "全部用户";
            case "ROLE" -> "按角色";
            case "USERS" -> "指定用户";
            default -> entity.getScope();
        });
        view.setScopeValue(entity.getScopeValue());
        view.setTitle(entity.getTitle());
        view.setContent(entity.getContent());
        view.setLinkUrl(entity.getLinkUrl());
        view.setValidFrom(entity.getValidFrom());
        view.setValidTo(entity.getValidTo());
        view.setStatus(entity.getStatus());
        view.setScheduledAt(entity.getScheduledAt());
        view.setRecipientCount(entity.getRecipientCount());
        view.setDeliveredCount(entity.getDeliveredCount());
        view.setCreatedBy(entity.getCreatedBy());
        view.setCreatedAt(entity.getCreatedAt());
        view.setSentAt(entity.getSentAt());
        view.setRevokedAt(entity.getRevokedAt());
        return view;
    }
}
