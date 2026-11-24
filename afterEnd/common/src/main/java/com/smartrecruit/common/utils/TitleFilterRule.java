package com.smartrecruit.common.utils;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 标题标记规则（表 {@code title_filter_rule}）。T216 从 job-service 迁到 common，
 * 让查询侧（job-service）与采集入库侧（admin-service）共用同一份模型与匹配逻辑。
 *
 * <p><b>字段与注解与 T201 原版逐字一致</b> —— MyBatis-Plus 的映射行为不变。
 * action 列保留 {@code drop} 取值；当前库里 15 条全是 {@code flag}。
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

    /** flag | drop（drop 默认不启用，见 TitleFlagMatcher / admin 侧开关） */
    @TableField("action")
    private String action;

    @TableField("enabled")
    private Integer enabled;

    @TableField("note")
    private String note;
}
