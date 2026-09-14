package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * 生成经历素材草稿的请求。
 *
 * <p>{@code resumeId} 可空 —— 不传时取该用户**最新一份**简历；
 * 传了的话服务层会校验这份简历确实属于当前用户（越权取别人的经历会被拒绝）。
 */
@Data
public class StoryDraftRequest {

    private Long resumeId;

    /** 想让模型重点拆成几类素材；不传时按 6 类里最可能命中的几类自动出。 */
    private String questionType;
}
