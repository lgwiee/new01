package com.smartrecruit.common.enums;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 站内通知的类型字典（T67 §C）。
 *
 * <p>为什么要单独建一个枚举，而不是在生成通知的代码里写字符串字面量：
 * 通知表上有一条 <b>唯一索引 (user_id, type, biz_type, biz_id)</b> 在兜幂等 ——
 * 一旦某处把 {@code "APPLICATION_STALE"} 手打成 {@code "APPLICATION_STALED"}，
 * 幂等键就换了一把，同一件事会开始重复堆提醒，而这种错误**不会报错**，只会悄悄多出重复行。
 * 所以类型码只在这里定义一次，其它地方一律引用 {@link #getCode()}。
 *
 * <p>{@link #getBizType()} 是"这条通知说的是哪个业务域"：同一个人将来可能同时收到
 * 投递提醒、简历提醒、岗位提醒，幂等键里带上它，不同业务域之间才不会互相挤掉。
 */
public enum NotificationType {

    /**
     * 投递超期未更新：非终态且超过 14 天没有任何状态变更。
     *
     * <p>判据与"投递流水线体检"第 3 段完全一致（共用同一个阈值常量与同一套终态判定），
     * 保证"体检里看到的"和"通知里提醒的"永远是同一批数据。
     */
    APPLICATION_STALE("投递超期无进展", "APPLICATION", "投递流水线");

    private final String code;
    private final String label;
    private final String bizType;
    private final String bizTypeLabel;

    NotificationType(String label, String bizType, String bizTypeLabel) {
        this.code = name();
        this.label = label;
        this.bizType = bizType;
        this.bizTypeLabel = bizTypeLabel;
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    /** 业务域码（幂等键的第三段）。 */
    public String getBizType() {
        return bizType;
    }

    public String getBizTypeLabel() {
        return bizTypeLabel;
    }

    /** 忽略大小写解析；认不出来返回 null。 */
    public static NotificationType of(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        for (NotificationType type : values()) {
            if (type.code.equalsIgnoreCase(trimmed) || type.label.equals(trimmed)) {
                return type;
            }
        }
        return null;
    }

    public static List<String> codes() {
        return java.util.Arrays.stream(values()).map(NotificationType::getCode).collect(Collectors.toList());
    }

    public static List<Map<String, Object>> options() {
        return java.util.Arrays.stream(values()).map(type -> {
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("code", type.code);
            option.put("label", type.label);
            option.put("bizType", type.bizType);
            option.put("bizTypeLabel", type.bizTypeLabel);
            return option;
        }).collect(Collectors.toList());
    }

    @Override
    public String toString() {
        return code;
    }
}
