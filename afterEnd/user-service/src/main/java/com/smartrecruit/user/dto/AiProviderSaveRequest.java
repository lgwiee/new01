package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * {@code PUT /api/user/ai-config/provider} 的请求体（T98，T100 修正 apiKey 语义）。
 *
 * <p><b>apiKey 的三态（T100 起，与旧接口 {@link AiConfigUpdateRequest} 完全一致）</b>：
 * <ul>
 *   <li>字段缺失 / {@code null} → <b>保持不变</b>（T100：null 不再表示清除）；</li>
 *   <li>空字符串 {@code ""} → <b>保持不变</b>（只改 baseUrl/model 时用）；</li>
 *   <li>{@code "__CLEAR__"} → <b>清除</b>该通道的 Key（唯一清除方式）；</li>
 *   <li>其它非空字符串 → 覆盖保存（服务端 AES/GCM 加密后入库）。</li>
 * </ul>
 * <p>T100 之前 {@code null} 也算清除，而 JSON 字段缺失就是 {@code null} ——
 * 于是"只改模型"的请求会把 Key 抹掉（真实事故，见 {@link AiConfigUpdateRequest} 类注释）。
 * 现在把"缺字段"解释成"不动"，破坏性操作必须显式表达。
 */
@Data
public class AiProviderSaveRequest {

    /** 必填：deepseek / zhipu / openai。 */
    private String provider;

    /** 可选：留空用预设（或该通道上次保存的值）。 */
    private String baseUrl;

    /** 可选：留空用预设。 */
    private String model;

    /** 见类注释的三态语义。 */
    private String apiKey;

    /** 显式清除 Key 的<b>唯一</b>标记（{@code null} 不再表示清除）。 */
    public static final String CLEAR_FLAG = AiConfigUpdateRequest.CLEAR_FLAG;
}
