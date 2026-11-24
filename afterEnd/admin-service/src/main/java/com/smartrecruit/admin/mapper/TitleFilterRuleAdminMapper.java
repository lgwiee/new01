package com.smartrecruit.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.common.utils.TitleFilterRule;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * T216：admin-service 读同一张 {@code title_filter_rule} 表。
 *
 * <p>查询侧（job-service）只读 flag 规则；采集侧还要知道 drop 规则才能落实
 * {@code title.filter.enforce} 开关，所以这里分成两条查询，但两者都带
 * {@code enabled=1}。表不存在时由 {@link com.smartrecruit.admin.service.TitleRuleCache}
 * 降级成空规则，采集不中断。
 */
@Mapper
public interface TitleFilterRuleAdminMapper extends BaseMapper<TitleFilterRule> {

    @Select("SELECT id, pattern, match_type AS matchType, action, enabled, note "
            + "FROM title_filter_rule WHERE enabled = 1 AND action = 'flag' ORDER BY id")
    List<TitleFilterRule> listEnabledFlagRules();

    @Select("SELECT id, pattern, match_type AS matchType, action, enabled, note "
            + "FROM title_filter_rule WHERE enabled = 1 AND action = 'drop' ORDER BY id")
    List<TitleFilterRule> listEnabledDropRules();

    /** 管理端只读清单：不过滤 enabled/action，返回全部规则。 */
    @Select("SELECT id, pattern, match_type AS matchType, action, enabled, note "
            + "FROM title_filter_rule ORDER BY id")
    List<TitleFilterRule> listAllRules();
}
