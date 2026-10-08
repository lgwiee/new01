package com.smartrecruit.common.enums;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 面试题库的「难度」字典（T67 §B）。
 *
 * <p>只有三档，刻意不细分：题库的用途是"对着题库过一遍、查漏补缺"，
 * 三档已足够让使用者决定"先刷哪一档"，再多就是无意义的管理负担。
 *
 * <p>排序权重 {@link #weight} 用于"简单在前"的稳定排序 ——
 * 不把中文标签写进 ORDER BY（那是连接层字符集的老坑，见建表脚本说明）。
 */
public enum QuestionDifficulty {

    EASY("简单", 1),
    MEDIUM("中等", 2),
    HARD("困难", 3);

    private final String code;
    private final String label;
    private final int weight;

    QuestionDifficulty(String label, int weight) {
        this.code = name();
        this.label = label;
        this.weight = weight;
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    /** 由简到难的排序权重（1/2/3）。 */
    public int getWeight() {
        return weight;
    }

    /** 忽略大小写解析；认不出来返回 null。 */
    public static QuestionDifficulty of(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        for (QuestionDifficulty difficulty : values()) {
            if (difficulty.code.equalsIgnoreCase(trimmed) || difficulty.label.equals(trimmed)) {
                return difficulty;
            }
        }
        return null;
    }

    public static List<String> codes() {
        return java.util.Arrays.stream(values()).map(QuestionDifficulty::getCode).collect(Collectors.toList());
    }

    public static List<Map<String, Object>> options() {
        return java.util.Arrays.stream(values()).map(difficulty -> {
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("code", difficulty.code);
            option.put("label", difficulty.label);
            option.put("weight", difficulty.weight);
            return option;
        }).collect(Collectors.toList());
    }

    @Override
    public String toString() {
        return code;
    }
}
