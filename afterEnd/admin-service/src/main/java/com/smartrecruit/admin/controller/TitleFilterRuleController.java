package com.smartrecruit.admin.controller;

import com.smartrecruit.admin.mapper.TitleFilterRuleAdminMapper;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.utils.TitleFilterRule;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * T216：管理端只读的标题规则清单（<b>本单不做前端</b>）。
 *
 * <p>路径在 {@code /api/admin/**} 下，{@link com.smartrecruit.common.security.AdminOnlyAuthFilter}
 * 已经按前缀覆盖（admin-service 的 SecurityConfig 声明了 {@code * /api/admin/**}），
 * 所以这里不再自己判角色：无 token 401、求职者 403、管理员放行。
 *
 * <p>实体恰好只有 id / pattern / matchType / action / enabled / note 六个字段，
 * 与工单要求的返回字段一一对应，不需要再包一层 DTO。
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class TitleFilterRuleController {

    private final TitleFilterRuleAdminMapper mapper;

    @GetMapping("/title-filter-rules")
    public Result<List<TitleFilterRule>> list() {
        List<TitleFilterRule> rules = mapper.listAllRules();
        return Result.success(rules == null ? List.of() : rules);
    }
}
