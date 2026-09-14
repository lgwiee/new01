package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * 确认入库一条经历素材（{@code POST /api/story}）。
 *
 * <p>{@link #confirmed} 是**必填且必须为 true** 的：这个接口同时承担
 * "用户已确认"这一步。草稿只从 {@code POST /api/story/draft} 出来、不进库；
 * 只有这里带确认标记的提交才会写 {@code interview_story} ——
 * 于是"不许自动编造经历"在代码层面成立，而不是靠约定。
 *
 * <p>{@code userId} 同样从 Authorization 头解析，不在请求体里。
 */
@Data
public class StoryCreateRequest {

    private String title;

    /** 问题类型码（6 个之一）或中文标签。 */
    private String questionType;

    private String situation;

    private String task;

    /** 必填：连"具体做了什么"都写不出来，这条素材对回答没有价值。 */
    private String action;

    private String result;

    private String reflection;

    private String tags;

    /** 来源：MANUAL（手写）/ AI_DRAFT（AI 草稿经确认采纳）。认不出来时按 MANUAL。 */
    private String origin;

    /** AI 草稿取材的简历 id，手写为 null。 */
    private Long sourceResumeId;

    /** 必须为 true 才入库。 */
    private Boolean confirmed;
}
