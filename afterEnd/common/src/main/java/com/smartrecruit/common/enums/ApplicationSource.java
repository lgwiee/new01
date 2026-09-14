package com.smartrecruit.common.enums;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 投递来源渠道字典 —— 漏斗里"各来源通过率"的分组维度。
 *
 * <p>为什么需要它：漏斗只按状态分组看不出"哪条路径更好使"。
 * 把来源拆开之后才能回答"从智能推荐进去的投递，是不是比手动加的更容易进面试"——
 * 这正是本系统"匹配 → 投递"闭环唯一能自我验证的指标。
 */
public enum ApplicationSource {

    RECOMMEND("推荐投递", "从「智能推荐」页把岗位直接加进流水线"),
    FAVORITE("收藏投递", "从「匹配历史」里收藏过的岗位发起投递"),
    MANUAL("手动投递", "自己在岗位列表里手动加进来的（站外投递也归这类）");

    private final String code;
    private final String label;
    private final String description;

    ApplicationSource(String label, String description) {
        this.code = name();
        this.label = label;
        this.description = description;
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    public String getDescription() {
        return description;
    }

    /** 默认来源：用户没指定时按手动投递处理（不许瞎猜成"推荐"，那会污染通过率）。 */
    public static ApplicationSource defaultSource() {
        return MANUAL;
    }

    /** 忽略大小写解析；认不出来返回 null，由调用方决定是拒绝还是回落到默认值。 */
    public static ApplicationSource of(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        for (ApplicationSource source : values()) {
            if (source.code.equalsIgnoreCase(trimmed) || source.label.equals(trimmed)) {
                return source;
            }
        }
        return null;
    }

    public static List<String> codes() {
        return java.util.Arrays.stream(values()).map(ApplicationSource::getCode).collect(Collectors.toList());
    }

    public static List<Map<String, Object>> options() {
        return java.util.Arrays.stream(values()).map(source -> {
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("code", source.code);
            option.put("label", source.label);
            option.put("description", source.description);
            return option;
        }).collect(Collectors.toList());
    }

    @Override
    public String toString() {
        return code;
    }
}
