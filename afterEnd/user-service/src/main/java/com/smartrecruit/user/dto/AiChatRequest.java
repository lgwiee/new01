package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * <b>服务内部</b>接口 {@code POST /internal/ai/chat} 的请求体，仅供 match-service 调用。
 *
 * <p>为什么把"调用 DeepSeek"这一步放在 user-service：
 * Key 的密文、解密密钥、免费额度计数全都在 user-service 手里，
 * match-service 只要把提示词递进来、把文案拿回去即可——
 * <b>明文 Key 不跨服务、不出接口、不进日志</b>（需求书 5.3 + 验收 ⑥）。
 */
@Data
public class AiChatRequest {

    /** 系统提示词（角色与硬约束）。 */
    private String systemPrompt;

    /** 用户提示词（简历/岗位/规则匹配结果等业务数据）。 */
    private String userPrompt;

    /** 生成上限，给 0 或 null 时用默认值。 */
    private Integer maxTokens;
}
