package com.smartrecruit.match.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 投递流水线的一行（T16/P3，表 {@code application}）。
 *
 * <p>{@link #status} 与 {@link #source} 在库里是英文码，<b>不要</b>在这里写中文常量：
 * 两者的合法取值由 {@code com.smartrecruit.common.enums.ApplicationStatus} /
 * {@code ApplicationSource} 统一收口，任何比较都必须先经它们解析。
 */
@Data
@TableName("application")
public class Application {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("user_id")
    private Long userId;

    @TableField("job_id")
    private Long jobId;

    /** 来源匹配记录（match_record.id）；手动加进流水线时为 null。 */
    @TableField("match_id")
    private Long matchId;

    /** 状态码，取值见 {@code ApplicationStatus} 的 7 个 code。 */
    @TableField("status")
    private String status;

    /** 来源渠道码，取值见 {@code ApplicationSource} 的 4 个 code（含 T229 的 AI，只由发送成功自动写入）。 */
    @TableField("source")
    private String source;

    /** 真正把简历投出去的时刻；还是"待投递"时为 null。 */
    @TableField("applied_at")
    private LocalDateTime appliedAt;

    /**
     * 当前状态是什么时候变成的 —— 平均停留时长靠它算。
     *
     * <p>它和 {@code updated_at} 的区别：改个备注也会动 {@code updated_at}，
     * 但"在某个状态里待了多久"只应由状态变更来推进。两个字段分开存，
     * 改备注就不会污染漏斗的停留时长。
     */
    @TableField("status_changed_at")
    private LocalDateTime statusChangedAt;

    @TableField("note")
    private String note;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
