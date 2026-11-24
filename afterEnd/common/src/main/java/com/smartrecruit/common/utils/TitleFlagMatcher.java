package com.smartrecruit.common.utils;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 标题规则的<b>纯判定</b>（不查库、不改数据、不删结果）。
 *
 * <p>T216：从 {@code com.smartrecruit.job.util} 原样迁到 common，供查询侧与采集入库侧共用。
 * 方法签名、正则 flag、大小写口径、返回值与 T201 版本逐字一致，行为不变。
 *
 * <p>拆成纯函数是为了能单测：规则本身来自可配置表，但"一条规则命中不命中标题"
 * 与 Spring / MyBatis 无关，用不着起容器。
 *
 * <p><b>边界</b>：命中只返回一个标记字符串，查询侧调用方把它写进
 * {@code JobListItemVO.filteredReason}；采集侧调用方用它决定是否记 title_flag_log。
 * 本类不返回"是否删除"，也不直接删任何数据。
 */
public final class TitleFlagMatcher {

    /** 验收要求的固定标记值。 */
    public static final String REASON_TITLE_BLACKLIST = "title_blacklist";

    private static final int REGEX_FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private TitleFlagMatcher() {
    }

    /**
     * 单条规则是否命中标题。
     *
     * @param title      岗位标题，null / 全空白一律不命中（空标题不能被误标）
     * @param pattern    规则串
     * @param matchType  contains（大小写不敏感的子串）或 regex（大小写不敏感的 find）
     * @return 命中为 true；坏正则 / 空规则 / 空串一律 false，绝不抛异常到列表接口
     */
    public static boolean matches(String title, String pattern, String matchType) {
        if (title == null || title.isBlank() || pattern == null || pattern.isBlank()) {
            return false;
        }
        if ("regex".equalsIgnoreCase(matchType)) {
            try {
                return Pattern.compile(pattern, REGEX_FLAGS).matcher(title).find();
            } catch (PatternSyntaxException e) {
                // 配置表里写错正则不能让岗位列表挂掉；当作没配这条规则。
                return false;
            }
        }
        // 默认走 contains。大小写统一到 ROOT，避免土耳其语 locale 下 I/ı 的坑
        //（与 JobListAggregator.normalize 同一口径），也和 MySQL utf8mb4_0900_ai_ci
        // 的 LIKE 不区分大小写对齐。
        return title.toLowerCase(Locale.ROOT).contains(pattern.toLowerCase(Locale.ROOT));
    }

    /**
     * 命中任意一条启用规则就返回标记值，否则 null。
     *
     * <p>只处理 {@code flag}：Mapper 已经把范围收窄到 action='flag'，
     * 这里再判一次 enabled 是为了单测能直接构造规则对象验证停用规则不生效。
     * <b>没有 drop 分支</b> —— T201 查询侧不按规则删任何结果；
     * T216 采集侧的 drop 拦截由 admin-service 的 enforce 开关决定，不在这里。
     */
    public static String reasonIfFlagged(String title, List<TitleFilterRule> rules) {
        if (rules == null || rules.isEmpty()) {
            return null;
        }
        for (TitleFilterRule rule : rules) {
            if (rule == null || rule.getEnabled() == null || rule.getEnabled() != 1) {
                continue;
            }
            if (matches(title, rule.getPattern(), rule.getMatchType())) {
                return REASON_TITLE_BLACKLIST;
            }
        }
        return null;
    }
}
