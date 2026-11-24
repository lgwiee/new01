package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.common.utils.TitleFilterRule;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * T201：只读取「启用且用于标记」的规则。
 *
 * <p>WHERE 里写死 {@code action='flag'} 是刻意的：本单不实现 drop，
 * 也不允许代码里出现「查到 drop 规则 → 把结果删掉」的分支。
 * 表里的 {@code drop} 只是一个保留取值，要让应用读到它，必须先另开工单改口径。
 *
 * <p>表还没建（迁移脚本没跑）时这条 SQL 会抛异常，由
 * {@code JobServiceImpl} 包 try/catch 降级成「无规则」——
 * 不能因为一张可选的配置表没建，就让整个岗位列表 500。
 */
@Mapper
public interface TitleFilterRuleMapper extends BaseMapper<TitleFilterRule> {

    @Select("SELECT id, pattern, match_type AS matchType, action, enabled, note "
            + "FROM title_filter_rule WHERE enabled = 1 AND action = 'flag' ORDER BY id")
    List<TitleFilterRule> listEnabledFlagRules();
}
