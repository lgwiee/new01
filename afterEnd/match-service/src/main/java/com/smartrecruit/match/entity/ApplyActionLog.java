package com.smartrecruit.match.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** T221 操作留痕：检索 / 通过 / 跳过 / 生成招呼语 / 确认发送。 */
@Data
@TableName("apply_action_log")
public class ApplyActionLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("user_id")
    private Long userId;

    /** 整批检索记为 null；其余动作指向具体队列项。 */
    @TableField("queue_id")
    private Long queueId;

    @TableField("action")
    private String action;

    @TableField("detail")
    private String detail;

    @TableField("created_at")
    private LocalDateTime createdAt;
}
