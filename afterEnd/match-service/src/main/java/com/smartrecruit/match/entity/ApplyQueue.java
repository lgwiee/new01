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

    /**
     * T230 来源：{@code SEARCH} 我搜到的（检索 / 从岗位库加入）/ {@code INBOUND} 对方找来的 /
     * {@code IMPORT} 预留（本单没有写入方）。
     *
     * <p>只升不降：SEARCH 行一旦被对方主动联系，同步时改成 INBOUND；INBOUND 永远不会被改回 SEARCH。
     * 来源变化**不触碰** {@link #status} —— 用户已经通过的 / 跳过的 / 发过的，结论照旧。
     */
    @TableField("source")
    private String source;

    @TableField("score")
    private Integer score;

    /** 四分项固定前缀 + 人话，格式见 {@code ApplyQueueScorer#buildReason}。 */
    @TableField("reason")
    private String reason;

    @TableField("hit_skills")
    private String hitSkills;

    @TableField("miss_skills")
    private String missSkills;

    /**
     * T230 对方最后一句，存成 {@code 滕女士：方便发一份你的简历过来吗}（按首个「：」拆出姓名）。
     * 只有 {@code source=INBOUND} 的行有值。
     */
    @TableField("inbound_summary")
    private String inboundSummary;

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
