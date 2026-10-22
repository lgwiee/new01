package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * {@code PUT /api/user/ai-config/provider} 的请求体（T98）。
 *
 * <p><b>apiKey 的三种语义，与旧接口 {@link AiConfigUpdateRequest} 完全一致</b>
 * （前端不用记两套规则）：
 * <ul>
 *   <li>空字符串 {@code ""} → <b>保持不变</b>（只改 baseUrl/model 时用）；</li>
 *   <li>{@code null} 或 {@code __CLEAR__} → <b>清除</b>该通道的 Key；</li>
 *   <li>其它非空字符串 → 覆盖保存（服务端 AES/GCM 加密后入库）。</li>
 * </ul>
 * 注意 JSON 里<b>整个字段缺失</b>也会反序列化成 {@code null}，等同于"清除"。
 * 前端保存表单时必须显式带 {@code apiKey}（留空发 {@code ""}），
 * 否则会出现"只想改模型名，结果把 Key 清掉了"。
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

    /** 显式清除 Key 的特殊值（与 {@code null} 等价）。 */
    public static final String CLEAR_FLAG = AiConfigUpdateRequest.CLEAR_FLAG;
}
