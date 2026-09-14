package com.smartrecruit.common.enums;

/**
 * 经历素材的来源字典 —— "这条是我写的还是 AI 编的"必须永远答得出来。
 *
 * <p>只保留两个取值是有意的：素材库入库的每一行都**必须**是用户确认过的，
 * 所以不存在"AI 直接写入"这个取值。{@code AI_DRAFT} 记的是
 * "内容是 AI 起草、由用户确认采纳"，担责的仍然是人。
 */
public enum StoryOrigin {

    MANUAL("用户手写", "用户自己一条一条写下来的"),
    AI_DRAFT("AI 草稿（已确认）", "AI 根据简历起草，用户修改并确认后采纳");

    private final String code;
    private final String label;
    private final String description;

    StoryOrigin(String label, String description) {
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

    /** 默认来源：用户没说明就按手写算 —— 不许把不确定的东西记成"AI 起草"，那会低估用户的贡献。 */
    public static StoryOrigin defaultOrigin() {
        return MANUAL;
    }

    /** 忽略大小写解析；认不出来返回 null，由调用方决定是拒绝还是回落默认值。 */
    public static StoryOrigin of(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        for (StoryOrigin origin : values()) {
            if (origin.code.equalsIgnoreCase(trimmed) || origin.label.equals(trimmed)) {
                return origin;
            }
        }
        return null;
    }

    @Override
    public String toString() {
        return code;
    }
}
