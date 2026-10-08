package com.smartrecruit.common.enums;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 面试题库的「方向」字典（T67 §B）。
 *
 * <p>四个方向是围绕**本专业（Java 企业应用开发）求职**的实际考察面来定的，
 * 而不是随便分的：前三项是技术基本面，第四项 PROJECT 是"把你简历上的项目问透" ——
 * 校招面试里这一项权重往往最高，所以单独列一类，题目也刻意贴本项目（微服务 + 网关 + 匹配算法）。
 *
 * <p>与 {@code ApplicationStatus} / {@code ApplicationSource} 同一套做法：
 * 库里存英文 code，中文标签只在这里定义一次，前端通过 {@code /api/question/options} 拿字典渲染。
 */
public enum QuestionDirection {

    JAVA_BASIC("Java 基础", "语言与 JVM：集合、并发、异常、内存模型"),
    SPRING("Spring", "Spring / Spring Boot / Spring Cloud：IoC、AOP、事务、微服务组件"),
    DATABASE("数据库", "MySQL：索引、事务、隔离级别、SQL 优化"),
    PROJECT("项目深挖", "把简历上的项目讲透：架构选型、链路设计、难点与取舍");

    private final String code;
    private final String label;
    private final String description;

    QuestionDirection(String label, String description) {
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

    /** 忽略大小写解析；认不出来返回 null，由调用方决定是拒绝还是忽略该筛选条件。 */
    public static QuestionDirection of(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        for (QuestionDirection direction : values()) {
            if (direction.code.equalsIgnoreCase(trimmed) || direction.label.equals(trimmed)) {
                return direction;
            }
        }
        return null;
    }

    public static List<String> codes() {
        return java.util.Arrays.stream(values()).map(QuestionDirection::getCode).collect(Collectors.toList());
    }

    public static List<Map<String, Object>> options() {
        return java.util.Arrays.stream(values()).map(direction -> {
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("code", direction.code);
            option.put("label", direction.label);
            option.put("description", direction.description);
            return option;
        }).collect(Collectors.toList());
    }

    @Override
    public String toString() {
        return code;
    }
}
