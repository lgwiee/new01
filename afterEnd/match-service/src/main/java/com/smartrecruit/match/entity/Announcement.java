package com.smartrecruit.match.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 一条管理端公告的档案（T193 §C，表 {@code announcement}）。
 *
 * <p><b>它不是"第 N 个人的通知"</b>：这里只存一次发放动作（发了什么、发给谁、什么时候、
 * 有效期、有没有撤回）。每个接收者的那一行在 {@code notification} 表里，
 * {@code biz_id = announcement.id}。所以"已读"仍由 notification.is_read 表达，
 * 不需要第二张回执表。
 *
 * <p><b>状态机</b>：SCHEDULED（定时，只存不发）→ SENT（手动"立即发送"后）→ REVOKED（撤回）。
 * 系统里<b>没有</b>任何定时任务去扫 SCHEDULED：工单明确"不要定时群发"，
 * 到点是否发出由管理员在后台点按钮决定。
 */
@Data
@TableName("announcement")
public class Announcement {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** ALL / ROLE / USERS。 */
    @TableField("scope")
    private String scope;

    /** ROLE=角色值；USERS=逗号分隔的用户 id；ALL=NULL。 */
    @TableField("scope_value")
    private String scopeValue;

    @TableField("title")
    private String title;

    @TableField("content")
    private String content;

    /** 站内相对路径；NULL=不跳转。 */
    @TableField("link_url")
    private String linkUrl;

    @TableField("valid_from")
    private LocalDateTime validFrom;

    @TableField("valid_to")
    private LocalDateTime validTo;

    /** SCHEDULED / SENT / REVOKED。 */
    @TableField("status")
    private String status;

    /** 只记录，不触发自动发送。 */
    @TableField("scheduled_at")
    private LocalDateTime scheduledAt;

    @TableField("recipient_count")
    private Integer recipientCount;

    @TableField("delivered_count")
    private Integer deliveredCount;

    @TableField("created_by")
    private Long createdBy;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("sent_at")
    private LocalDateTime sentAt;

    @TableField("revoked_at")
    private LocalDateTime revokedAt;

    @TableField("revoked_by")
    private Long revokedBy;
}
