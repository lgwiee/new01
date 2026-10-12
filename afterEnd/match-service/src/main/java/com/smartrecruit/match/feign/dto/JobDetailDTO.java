package com.smartrecruit.match.feign.dto;

import lombok.Data;

import java.util.List;

@Data
public class JobDetailDTO {

    private Long id;
    /** 岗位来源（boss / 智联 …）。MatchDetail.vue 左上角要显示这个标签。 */
    private String source;

    /**
     * T72 §6：岗位在**来源平台上的原始链接**（{@code job.source_url}）。
     *
     * <p>兜底声明：本字段一直存在于 job-service 的 {@code /api/job/detail/{id}} 响应里
     * （T71 的岗位详情页「去官网投递」按钮用的就是它），但<b>这个 Feign DTO 原先没有
     * 声明它</b> ⇒ Jackson 反序列化时被静默丢弃 ⇒ 匹配详情页拿不到、也就没法给
     * 「去官网投递」入口（用户报的正是这个）。
     *
     * <p>字段名必须与 job-service 响应里的 JSON 键**逐字一致**（{@code sourceUrl}），
     * 否则同样会被静默丢掉 —— 这类"少写一个字段不报错、只是功能不生效"的问题
     * 不会有任何编译期或运行期提示，只能靠对照两个 DTO。
     */
    private String sourceUrl;

    private String title;
    private String companyName;
    private String city;
    private String salaryRange;
    private String experienceRequired;
    private String educationRequired;
    private String description;
    private String welfare;
    private List<String> skills;
}
