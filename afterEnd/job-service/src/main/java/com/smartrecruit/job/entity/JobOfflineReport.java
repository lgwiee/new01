package com.smartrecruit.job.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户上报的岗位下架标注（T107，表 {@code job_offline_report}）。
 *
 * <p><b>它和 {@code job.status} 的关系：互不影响。</b>用户标注只进"核实队列"，
 * <b>绝不直接改岗位状态</b> —— 一个人点一下就把岗位从全站列表里摘掉，误伤面太大。
 * 只有管理员点"确认下架"、走 T102 的 {@code updateStatus} 之后，{@code job.status} 才会变。
 *
 * <p><b>唯一键 {@code uk_job_user(job_id, user_id)}</b> 是"同一用户对同一岗位只能标一次"的
 * 唯一实现处：做成数据库约束而不是 Java 里"先查再插" —— 用户连点两下、两个请求并发进来时，
 * "先查"两边都可能查到 0 条，然后各插一行。交给唯一键则谁先插谁成功，后一个被
 * {@code ON DUPLICATE} 挡掉，语义与 {@code notification} 表的幂等键完全一致。
 */
@Data
@TableName("job_offline_report")
public class JobOfflineReport {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 被标注的岗位（job.id）。不加外键，理由见建表脚本的文件头。 */
    @TableField("job_id")
    private Long jobId;

    /** 标注人（sys_user.id）。只从 token 取，不接受前端传入。 */
    @TableField("user_id")
    private Long userId;

    /** 用户填的原因，原样存（页面打不开 / 已招满 / 职位取消 / 其它…）。 */
    @TableField("reason")
    private String reason;

    /** 0=待核实 1=确认下架 2=驳回(未下架) 3=重复忽略。取值见 {@code OfflineReportConstants}. */
    @TableField("status")
    private Integer status;

    /** 核实人（管理员 id）；待核实时为 null。 */
    @TableField("reviewed_by")
    private Long reviewedBy;

    /**
     * 核实时刻。
     *
     * <p>恶意判定的连续天数就是按它的 {@code DATE()} 算的 —— 所以
     * 「同一自然日内被驳回两次」只算一天，这与工单"连续自然日累计"的口径一致。
     */
    @TableField("reviewed_at")
    private LocalDateTime reviewedAt;

    /** 核实备注；含 {@code malicious} 标记 = 本次驳回被判定为恶意。 */
    @TableField("review_note")
    private String reviewNote;

    /** 标注时刻。每日限额按 {@code created_at >= CURDATE()} 计数。 */
    @TableField("created_at")
    private LocalDateTime createdAt;
}
