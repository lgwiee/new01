package com.smartrecruit.match.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 招呼语草稿（T211）。
 *
 * <p><b>这个接口永远返回 200 + 一段可用的文案</b>，因为它的用途是"用户点一下就有东西可复制"：
 * 模型挂了、输出被正则拦了、技能完全不重合 —— 一律走中性模板并把 {@link #fallback} 置为 true。
 * 前端据 {@link #fallback} 决定要不要提示"这是模板，建议改一改再发"。
 */
@Data
public class GreetingDraftResponse {

    /** 60~120 字中文正文（模板兜底时可能略短，但仍是一段完整可复制的文案）。 */
    private String text;

    /**
     * 这段文案里**确实来自简历**的事实（技能名 / 公司 / 岗位），用于前端标注出处。
     *
     * <p>判据是"字面出现在正文里"，不是"我们喂给过模型"—— 后者会被模型忽略一部分，
     * 前端照着标注就等于替模型撒谎。
     */
    private List<String> usedFacts = new ArrayList<>();

    /** true = 这段是中性模板（模型不可用 / 输出被拦截 / 技能完全不重合），不是模型写的。 */
    private boolean fallback;

    /**
     * 给用户看的提示（{@code fallback} 时才有内容）。
     * 例如"该岗位要求的技能与你的简历重合度为 0，已使用中性模板；建议先补充相关经历再沟通。"
     */
    private String note;
}
