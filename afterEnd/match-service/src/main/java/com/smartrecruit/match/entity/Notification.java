package com.smartrecruit.match.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 站内通知的一行（T67 §C，表 {@code notification}）。
 *
 * <p><b>{@link #userId} 只允许服务端从 token 解析后写入</b>，任何接口都不接受前端传它 ——
 * 否则"给谁发通知"就等于"谁说了算"，A 可以往 B 的通知栏里塞东西。
 *
 * <p><b>{@code (user_id, type, biz_type, biz_id)} 是唯一键</b>（见建表脚本）：
 * 幂等由数据库保证，所以本类里没有任何"生成前先查有没有"的逻辑 ——
 * 那种写法在并发下会漏，而漏的表现正好就是"同一条提醒出现两遍"。
 *
 * <p>{@link #isRead} 用 {@code Integer} 而不是 {@code boolean}：
 * 一是与库里 {@code tinyint(1)} 一致、避免依赖驱动的类型推断，
 * 二是 Lombok 对 {@code boolean isRead} 生成的是 {@code isRead()}，
 * 会让 MyBatis-Plus 的字段推断与本类的 {@code @TableField} 命名风格不一致。
 */
@Data
@TableName("notification")
public class Notification {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 接收人（sys_user.id）—— 由服务端从 token 取，绝不来自请求体。 */
    @TableField("user_id")
    private Long userId;

    /** 通知类型码，取值见 {@code NotificationType}。 */
    @TableField("type")
    private String type;

    @TableField("title")
    private String title;

    /** 正文。生成时的快照，生成后不再改写（理由见建表脚本文件头）。 */
    @TableField("content")
    private String content;

    /** 业务域码，取值见 {@code NotificationType#getBizType()}。 */
    @TableField("biz_type")
    private String bizType;

    /** 业务主键（application.id / job_offline_report.id / announcement.id）。 */
    @TableField("biz_id")
    private Long bizId;

    /**
     * 可选站内跳转（T193，见 {@code t193_notification_chain.sql}）。
     * 存相对路径如 {@code /seeker/jobs?open=318}、{@code /admin/reports}；
     * NULL = 这条通知点了只标已读、不跳页（旧 5 种类型全是 NULL，行为不变）。
     */
    @TableField("link_url")
    private String linkUrl;

    /** 0=未读，1=已读。 */
    @TableField("is_read")
    private Integer isRead;

    @TableField("created_at")
    private LocalDateTime createdAt;

    /** 标记已读的时刻；未读为 null。 */
    @TableField("read_at")
    private LocalDateTime readAt;
}
