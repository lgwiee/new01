package com.smartrecruit.resume.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * AI 解析简历后的结构化结果。
 *
 * <p>字段与提示词中要求的 JSON 结构一一对应。
 * 用 @JsonIgnoreProperties(ignoreUnknown = true) 容忍模型多返回字段，
 * 避免模型多给一个 key 就整体反序列化失败。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiResumeParseResult {

    private String fullName;
    private String email;
    private String phone;
    private String summary;
    private String expectedCity;
    private String expectedSalary;

    private List<String> skills = new ArrayList<>();

    private List<Education> educations = new ArrayList<>();
    private List<WorkExperience> workExperiences = new ArrayList<>();

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Education {
        private String schoolName;
        private String degree;
        private String major;
        private String duration;
        private String description;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class WorkExperience {
        private String companyName;
        private String position;
        private String duration;
        private String description;
    }
}
