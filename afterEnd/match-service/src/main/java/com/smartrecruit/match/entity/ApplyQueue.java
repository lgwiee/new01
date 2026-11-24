package com.smartrecruit.match.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * T221 审阅队列的一行（表 {@code apply_queue}）。
 *
 * <p><b>这张表是"AI 找到的候选"，不是"已投递"。</b>只有用户当场点确认、
 * 采集端回读 DOM 成功后，{@link #status} 才会变成 SENT、{@link #sentAt} 才有值。
 * 任何后台逻辑都不许绕过这条闸门。
 */
@Data
@TableName("apply_queue")
public class ApplyQueue {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("user_id")
    private Long userId;

    @TableField("job_url")
    private String jobUrl;

    @TableField("job_id")
    private Long jobId;

    @TableField("title")
    private String title;

    @TableField("company")
    private String company;

    @TableField("city")
    private String city;

    @TableField("salary")
    private String salary;

    @TableField("platform")
    private String platform;

    @TableField("score")
    private Integer score;

    /** 四分项固定前缀 + 人话，格式见 {@code ApplyQueueScorer#buildReason}。 */
    @TableField("reason")
    private String reason;

    @TableField("hit_skills")
    private String hitSkills;

    @TableField("miss_skills")
    private String missSkills;

    @TableField("greeting")
    private String greeting;

    /** PENDING / APPROVED / REJECTED / SENT / FAILED。 */
    @TableField("status")
    private String status;

    @TableField("sent_at")
    private LocalDateTime sentAt;

    @TableField("fail_reason")
    private String failReason;

    @TableField("batch_id")
    private String batchId;

    @TableField("created_at")
    private LocalDateTime createdAt;
}
