package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * {@code PUT /api/user/ai-config} 的请求体。
 *
 * <p><b>apiKey 的三种语义（需求书 5.2 明确约定，前端必须照此发送）</b>：
 * <ul>
 *   <li>{@code apiKey} 为空字符串 {@code ""} → <b>保持不变</b>（前端输入框留空＝只改 model/baseUrl）</li>
 *   <li>{@code apiKey} 为 {@code null}，或等于 {@code __CLEAR__} → <b>清除</b>已保存的 Key</li>
 *   <li>其它非空字符串 → 覆盖保存（服务端加密后入库）</li>
 * </ul>
 *
 * <p>注意：JSON 里<b>整个字段缺失</b>也会被反序列化成 {@code null}，等同于"清除"。
 * 前端保存表单时务必显式带上 {@code apiKey} 字段（留空就发 {@code ""}），
 * 否则会出现"只想改模型名，结果把 Key 清掉了"的意外。
 */
@Data
public class AiConfigUpdateRequest {

    private String provider;

    private String baseUrl;

    private String model;

    private String apiKey;

    /** 显式清除 Key 的特殊值（与 {@code null} 等价，便于前端表单用字符串表达"清除"）。 */
    public static final String CLEAR_FLAG = "__CLEAR__";
}
