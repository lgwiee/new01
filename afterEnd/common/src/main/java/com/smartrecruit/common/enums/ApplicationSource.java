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
    MANUAL("手动投递", "自己在岗位列表里手动加进来的（站外投递也归这类）"),

    /**
     * T229：AI 找岗里由用户确认后、经采集端真实发出的投递。
     *
     * <p>为什么单列一种而不是并进 {@link #MANUAL}：漏斗里"各来源通过率"唯一能自我验证的
     * 就是"AI 挑出来的岗位是不是更容易进面试"，并进手动投递这个指标就永远算不出来。
     * 库里 {@code application.source} 是 {@code varchar(16)}，不是 DB ENUM，加值不需要改表。
     *
     * <p>它<b>只</b>由发送成功（{@code apply_queue.status=SENT}）后的自动落库写入。
     * 手动"补记岗位"不允许选它（下拉里不出现，接口直接传 {@code source=AI} 也会被拒）——
     * 一条没有真实发送的"AI 投递"会让上面那个指标失真。
     */
    AI("AI 投递", "AI 找岗里经你确认后由采集端真实发出的投递");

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
        return toOptions(values());
    }

    /**
     * 手动添加投递时可选的来源（T229）：{@link #AI} 以外的全部。
     *
     * <p>AI 只能由 AI 找岗发送成功后的自动落库写入 —— 它代表"这条招呼语真的发出去了"，
     * 而手动添加的投递没有这个事实。两者混在一个来源码下，"AI 挑的岗位是不是更容易进面试"
     * 这个漏斗里唯一能自我验证的指标就失真了。
     */
    public static List<ApplicationSource> manualSources() {
        return java.util.Arrays.stream(values()).filter(source -> source != AI).collect(Collectors.toList());
    }

    /** 同 {@link #options()}，但只含手动可选的来源（给"补记岗位"的下拉用）。 */
    public static List<Map<String, Object>> manualOptions() {
        return toOptions(manualSources().toArray(new ApplicationSource[0]));
    }

    private static List<Map<String, Object>> toOptions(ApplicationSource[] sources) {
        return java.util.Arrays.stream(sources).map(source -> {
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
