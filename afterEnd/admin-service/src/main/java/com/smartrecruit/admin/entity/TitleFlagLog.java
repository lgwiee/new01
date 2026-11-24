package com.smartrecruit.admin.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * T216：标题规则命中日志（表 {@code title_flag_log}）。
 *
 * <p>为什么单独一张表：{@code spider_log} 是「一个 URL 抓过一次」的去重日志，
 * url_hash 唯一；把标记塞进它的 note/url 会同时污染语义和唯一键。
 * 本表用 {@code UNIQUE(task_id, rule_id)} 实现"同任务同规则一条"。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("title_flag_log")
public class TitleFlagLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 采集任务 id（手工造数时可为 null） */
    @TableField("task_id")
    private Long taskId;

    /** title_filter_rule.id */
    @TableField("rule_id")
    private Long ruleId;

    /** 命中时的规则原文，规则删了也能追溯 */
    @TableField("pattern")
    private String pattern;

    /** flag | drop */
    @TableField("action")
    private String action;

    /** 采集端原始岗位 id */
    @TableField("source_job_id")
    private String sourceJobId;

    /** 入库成功的 job.id；被 drop 拦下时为 null */
    @TableField("job_id")
    private Long jobId;

    /** 第一条命中标题（聚合后只留一条样本） */
    @TableField("title")
    private String title;
}
