package com.smartrecruit.match.service;

import com.smartrecruit.match.dto.GreetingDraftResponse;
import com.smartrecruit.match.feign.dto.ResumeDTO;

/**
 * 招呼语草稿（T211 / docs/prompts/05-greeting-draft.md）。
 *
 * <p><b>只生成，不发送。</b>本接口的实现里没有、也不会出现任何：
 * 招聘平台的 HTTP 调用、Cookie 读取、浏览器点击模拟、站内消息发送。
 * 唯一的外部依赖是 user-service 的 AI 转发（生成文案），它按 token 扣用户自己的额度。
 */
public interface GreetingDraftService {

    /**
     * @param authorization 透传给 user-service，决定"用谁的 Key、扣谁的额度"
     * @param resume        已由 Controller 判定过可见性的简历（非 null）
     * @param jobId         岗位 id
     * @return 永远不会失败：模型不可用 / 输出被拦截 → {@code fallback=true} + 中性模板
     */
    GreetingDraftResponse draft(String authorization, ResumeDTO resume, Long jobId);
}
