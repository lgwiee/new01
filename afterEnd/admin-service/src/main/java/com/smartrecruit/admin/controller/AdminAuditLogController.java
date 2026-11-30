package com.smartrecruit.admin.controller;

import com.smartrecruit.common.audit.entity.AdminAuditLog;
import com.smartrecruit.common.audit.mapper.AdminAuditMapper;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 审计日志查询（T217 / docs/04-权限与审计.md §4）。
 *
 * <p>路径 {@code /api/admin/audit-logs} 命中 admin-service 的
 * {@code AdminOnlyAuthFilter.rule("*", "/api/admin/**")}，所以只有 role=1 能访问：
 * 无 token 401、普通用户 403，与既有管理端接口同一把锁，不在这里另写一套判定。
 *
 * <p><b>返回体刻意不带 params</b>：VO 里根本没有这个字段，SQL 也不 select 它。
 * 参数只落库给事后追溯用，不通过接口再散出去。
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminAuditLogController {

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AdminAuditMapper auditMapper;

    @GetMapping("/audit-logs")
    public Result<Map<String, Object>> list(
            @RequestParam(required = false) String action,
            @RequestParam(required = false) Long operatorId,
            @RequestParam(required = false) Long targetId,
            @RequestParam(required = false) String operatorName,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "1") Integer page,
            @RequestParam(defaultValue = "20") Integer size) {

        int pageNo = page == null ? 1 : page;
        int pageSize = size == null ? 20 : size;
        if (pageNo < 1 || pageSize < 1 || pageSize > 200) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), "page 需 ≥1，size 需在 1~200 之间");
        }

        LocalDateTime fromTime = boundary(from, true);
        LocalDateTime toTime = boundary(to, false);
        if (fromTime != null && toTime != null && fromTime.isAfter(toTime)) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(), "from 不能晚于 to");
        }

        long total = auditMapper.count(action, operatorId, operatorName, targetId, fromTime, toTime);
        List<AdminAuditLog> rows = auditMapper.page(action, operatorId, operatorName, targetId, fromTime, toTime,
                (long) (pageNo - 1) * pageSize, pageSize);

        List<AuditLogRow> records = rows.stream().map(row -> new AuditLogRow(
                row.getId(), row.getOperatorName(), row.getAction(), row.getLevel(),
                row.getTargetType(), row.getTargetId(), row.getResult(), row.getCreatedAt())).toList();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("records", records);
        data.put("total", total);
        data.put("page", pageNo);
        data.put("size", pageSize);
        return Result.success(data);
    }

    /** 只暴露这 8 个字段：没有 params，也没有 error_msg / ip。 */
    public record AuditLogRow(Long id, String operatorName, String action, String level,
                              String targetType, String targetId, String result, LocalDateTime createdAt) {
    }

    /**
     * 日期（yyyy-MM-dd）与时间戳（ISO 或 yyyy-MM-dd HH:mm:ss）都收；
     * 纯日期时 from 取当天 00:00、to 取当天 23:59:59.999...，避免前端传同一天查不到数据。
     */
    private LocalDateTime boundary(String text, boolean start) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String value = text.trim();
        try {
            LocalDate date = LocalDate.parse(value);
            return start ? date.atStartOfDay() : date.atTime(LocalTime.MAX);
        } catch (DateTimeParseException ignored) {
            // 继续按时间戳解析
        }
        try {
            return LocalDateTime.parse(value, DATE_TIME);
        } catch (DateTimeParseException ignored) {
            // 继续按 ISO 解析
        }
        try {
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("时间格式错误，应为 yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss：" + value);
        }
    }
}
