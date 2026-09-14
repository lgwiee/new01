package com.smartrecruit.match.service;

import com.smartrecruit.match.dto.StoryCreateRequest;
import com.smartrecruit.match.dto.StoryDraftRequest;
import com.smartrecruit.match.dto.StoryDraftResponse;
import com.smartrecruit.match.entity.InterviewStory;

import java.util.List;

/**
 * 经历素材库（T16/P3，面向在校生）。
 *
 * <p>与投递流水线同一条身份纪律：{@code userId} 只来自 Authorization 头。
 *
 * <p>{@link #draft} 与 {@link #create} 的分工是这个功能的核心设计：
 * 前者**只产草稿、绝不入库**，后者**必须带 confirmed=true 才入库**。
 * 需求书那句"不许自动编造经历"，落到代码上就是这两个方法之间那道人为的确认闸门。
 */
public interface InterviewStoryService {

    /** 当前用户的素材列表，可按问题类型筛选。 */
    List<InterviewStory> list(Long userId, String questionType);

    /** 单条素材（只能读自己的）。 */
    InterviewStory get(Long userId, Long storyId);

    /** 用户确认后入库。 */
    InterviewStory create(Long userId, StoryCreateRequest request);

    /** 修改一条已有素材（同样是确认语义：改动即用户主动提交）。 */
    InterviewStory update(Long userId, Long storyId, StoryCreateRequest request);

    void delete(Long userId, Long storyId);

    /** 从简历半自动生成 STAR 草稿；**不入库**，必须用户确认后走 create。 */
    StoryDraftResponse draft(Long userId, String authorization, StoryDraftRequest request);
}
