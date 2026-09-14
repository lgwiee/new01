package com.smartrecruit.match.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 一条**未入库**的素材草稿。
 *
 * <p>它只存在于接口响应里：用户看到之后可以改、可以删、可以只采纳其中几条，
 * 确认提交才走 {@code POST /api/story} 落库。所以 {@link #needsUserConfirm} 恒为 true ——
 * 这个字段不是装饰，它是在接口层面声明"以下内容还没有成为你的经历"。
 *
 * <p>{@link #placeholders} 列出 AI 不确定、留了待补充标记的字段。
 * 这一项是"不许编造"的具体落地：模型被要求在没有事实依据的地方写
 * {@code <待补充>} 而不是编一个数字，服务层再把含标记的字段挑出来提醒用户。
 */
@Data
public class StoryDraftItem {

    private String title;

    private String questionType;

    private String questionTypeLabel;

    private String situation;

    private String task;

    private String action;

    private String result;

    private String reflection;

    private String tags;

    /** 含"待补充"标记的字段名，提示用户必须自己补完。空列表表示没有留空。 */
    private List<String> placeholders = new ArrayList<>();

    /** 恒为 true：草稿必须经用户确认才可能入库。 */
    private boolean needsUserConfirm = true;
}
