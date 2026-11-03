package com.smartrecruit.resume.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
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

    /** 缺省文档类型：模型没给、或老版本提示词没要求这个字段时按简历算。 */
    private static final String TYPE_RESUME = "resume";

    /**
     * 这份文件到底是不是一份简历（T167）。
     *
     * <p><b>为什么默认是 {@code TRUE} 而不是 false</b>：向后兼容。这条链路有三处可能
     * 拿不到这个字段 —— 老版本提示词、模型偶尔漏答、以及单测里手工 new 出来的对象。
     * 默认 false 的话，一次漏答就会把真简历判成"不是简历"（误杀）；
     * 默认 true 最多退化成 T167 之前的行为（交给人手去补），不会误伤。
     *
     * <p>用包装类型而不是 {@code boolean}：模型显式返回 {@code "isResume": null} 时，
     * 原始类型会被默认成 false，又一次误杀。判定统一走 {@link #resumeFlagOrTrue()}。
     */
    @JsonProperty("isResume")
    private Boolean isResume = Boolean.TRUE;

    /** 模型判定的文档类型：{@code resume / contract / invoice / paper / other}。 */
    @JsonProperty("documentType")
    private String documentType;

    /** 模型拒收时的一句话理由（{@code isResume=true} 时应为空串）。 */
    @JsonProperty("rejectReason")
    private String rejectReason;

    private String fullName;
    private String email;
    private String phone;
    private String summary;
    private String expectedCity;
    private String expectedSalary;

    private List<String> skills = new ArrayList<>();

    private List<Education> educations = new ArrayList<>();
    private List<WorkExperience> workExperiences = new ArrayList<>();

    /**
     * {@link #isResume} 的"缺省视为 true"读取口径。
     *
     * <p>方法名刻意不叫 {@code isResumeOrDefault} —— 那样 Jackson 会把它当成
     * 第二个 {@code resumeOrDefault} 属性参与序列化/反序列化，多一个不该有的 key。
     */
    public boolean resumeFlagOrTrue() {
        return isResume == null || isResume;
    }

    /**
     * 文档类型的规范值：空 → {@code resume}（此时 isResume 只能是 true）；
     * 统一转小写 —— 模型偶尔会返回 "Contract"，不归一化会让
     * {@code documentTypeLabel} 认不出来、文案里也跟着出现大写英文。
     */
    public String documentTypeOrDefault() {
        return documentType == null || documentType.isBlank()
                ? TYPE_RESUME
                : documentType.trim().toLowerCase(java.util.Locale.ROOT);
    }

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
