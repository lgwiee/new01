package com.smartrecruit.common.audit.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 审计日志实体（T217），字段与 {@code docs/04-权限与审计.md} §3 逐列对应。
 *
 * <p>注意：{@code params} 只在写入侧使用；查询接口不会把它带回前端。
 */
@Data
@TableName("admin_audit_log")
public class AdminAuditLog {

    private Long id;
    private Long operatorId;
    private String operatorName;
    private String action;
    private String level;
    private String targetType;
    private String targetId;
    private String params;
    private String result;
    private String errorMsg;
    private String ip;
    private LocalDateTime createdAt;
}
