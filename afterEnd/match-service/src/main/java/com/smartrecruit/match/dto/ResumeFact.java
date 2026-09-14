package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * 一条"简历里的真实经历"—— AI 草稿的**唯一**取材来源。
 *
 * <p>工作经历与教育经历共用一个形状（{@code title} = 公司 / 学校，
 * {@code subTitle} = 职位 / 专业），因为对"拆成 STAR"这个任务来说两者没有区别。
 */
@Data
public class ResumeFact {

    private String title;

    private String subTitle;

    private String duration;

    private String description;

    /** 拼成给模型看的一行文本。空字段不占位，避免模型把"（空）"当成内容再扩写。 */
    public String toPromptLine() {
        StringBuilder sb = new StringBuilder();
        if (title != null && !title.isBlank()) {
            sb.append(title.trim());
        }
        if (subTitle != null && !subTitle.isBlank()) {
            sb.append(sb.length() > 0 ? " / " : "").append(subTitle.trim());
        }
        if (duration != null && !duration.isBlank()) {
            sb.append("（").append(duration.trim()).append("）");
        }
        String desc = description == null ? "" : description.trim();
        if (!desc.isEmpty()) {
            sb.append(sb.length() > 0 ? "：" : "").append(desc);
        }
        return sb.toString();
    }
}
