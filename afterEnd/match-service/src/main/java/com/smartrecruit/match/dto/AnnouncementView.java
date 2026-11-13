package com.smartrecruit.match.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 管理端公告列表的一行（T193 §C）。
 *
 * <p>把 {@code deliveredCount} 一起回显是有意的：管理员发完能立刻看到
 * "接收人数 55 / 实际写入 55"，撤回后这个数不变（行还在，只是读取侧不露面），
 * 于是"撤回 = 标记失效"与"撤回 = 删数据"在界面上分得清。
 */
@Data
public class AnnouncementView {

    private Long id;
    private String scope;
    private String scopeLabel;
    private String scopeValue;
    private String title;
    private String content;
    private String linkUrl;
    private LocalDateTime validFrom;
    private LocalDateTime validTo;
    private String status;
    private LocalDateTime scheduledAt;
    private Integer recipientCount;
    private Integer deliveredCount;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime sentAt;
    private LocalDateTime revokedAt;
}
