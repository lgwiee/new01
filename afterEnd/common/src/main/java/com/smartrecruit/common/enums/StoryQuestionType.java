package com.smartrecruit.common.enums;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 经历素材的"能回答哪类问题"字典 —— 面向**在校生**，不是"面试故事库"。
 *
 * <p>为什么取值是这几个而不是"你被问过什么问题"：在校生的经历就是课程项目、
 * 实训、竞赛、实习、毕设这几类，能被打磨的表达角度也就这几种。
 * 素材库的价值在于"把课设里那点事讲成一个有 S/T/A/R 的故事"，
 * 所以分类按**表达角度**切，而不是按"面过几家公司"切 ——
 * 后者会让一个还没有面试经历的学生觉得这个库跟他无关。
 */
public enum StoryQuestionType {

    PROJECT("项目经历", "课程项目 / 实训项目 / 毕设这类动手做过的东西"),
    COMPETITION("竞赛经历", "学科竞赛、编程比赛、创新创业大赛"),
    INTERNSHIP("实习经历", "暑期实习、企业实训、真实业务场景"),
    TEAMWORK("团队协作", "分工、扯皮、推进、跨人协作"),
    PROBLEM_SOLVING("问题解决", "踩坑、排障、方案取舍、性能优化"),
    GROWTH("学习与成长", "自学路线、错过的判断、复盘后的改变");

    private final String code;
    private final String label;
    private final String description;

    StoryQuestionType(String label, String description) {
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

    /** 忽略大小写解析；认不出来返回 null（不兜底，避免把脏数据洗成合法数据）。 */
    public static StoryQuestionType of(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        for (StoryQuestionType type : values()) {
            if (type.code.equalsIgnoreCase(trimmed) || type.label.equals(trimmed)) {
                return type;
            }
        }
        return null;
    }

    public static boolean isValid(String raw) {
        return of(raw) != null;
    }

    public static List<String> codes() {
        return java.util.Arrays.stream(values()).map(StoryQuestionType::getCode).collect(Collectors.toList());
    }

    public static List<Map<String, Object>> options() {
        return java.util.Arrays.stream(values()).map(type -> {
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("code", type.code);
            option.put("label", type.label);
            option.put("description", type.description);
            return option;
        }).collect(Collectors.toList());
    }

    @Override
    public String toString() {
        return code;
    }
}
