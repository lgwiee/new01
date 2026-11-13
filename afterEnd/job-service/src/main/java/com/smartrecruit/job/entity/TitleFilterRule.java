package com.smartrecruit.job.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * T201：标题标记规则（表 {@code title_filter_rule}）。
 *
 * <p><b>只标记，不删结果</b>：本单把命中的岗位在响应里写上
 * {@code filteredReason="title_blacklist"}，岗位照常返回。
 * {@code action} 列保留 {@code drop} 取值，但初始 15 条规则全是 {@code flag}，
 * 且读取方 {@code TitleFilterRuleMapper} 只查 {@code action='flag'} 的启用规则 ——
 * 代码里不存在「按规则删结果 / 不抓详情」的分支。
 *
 * <p>建表与初始数据见 {@code afterEnd/sql/t201_title_filter_rule.sql}（可重复执行）。
 */
@Data
@TableName("title_filter_rule")
public class TitleFilterRule {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("pattern")
    private String pattern;

    /** contains | regex */
    @TableField("match_type")
    private String matchType;

    /** flag | drop（drop 当前无启用规则，见类注释） */
    @TableField("action")
    private String action;

    @TableField("enabled")
    private Integer enabled;

    @TableField("note")
    private String note;
}
