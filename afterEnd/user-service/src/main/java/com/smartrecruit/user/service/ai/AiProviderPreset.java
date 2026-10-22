package com.smartrecruit.user.service.ai;

/**
 * 三家 AI 服务商的预设（T98）。
 *
 * <p><b>为什么用枚举而不是一张 Map</b>：预设要同时承担三件事 ——
 * 白名单（不认识的 provider 直接 400）、默认值（用户没填 baseUrl/model 时兜底）、
 * 展示名（前端卡片标题由后端给，避免前后端各维护一份中英文对照走偏）。
 * 放枚举里这三件事天然只有一个源。
 *
 * <p><b>baseUrl 的形态不是统一的</b>，这点最容易踩坑：
 * <ul>
 *   <li>DeepSeek 的域名根就是 base，真实接口在 {@code /v1/chat/completions}；</li>
 *   <li>智谱的 base 已经带版本段（{@code /api/paas/v4}），真实接口是再往后拼
 *       {@code /chat/completions} —— 若照抄 OpenAI 规则补 {@code /v1}，
 *       会打到 {@code /api/paas/v4/v1/chat/completions}，直接 404；</li>
 *   <li>OpenAI 的 base 是 {@code https://api.openai.com/v1}，同样是补 {@code /chat/completions}。</li>
 * </ul>
 * 因此路径拼接的判定放在 {@code AiChatClient#chatUrl}：base 已以 {@code /v数字} 结尾就只补
 * {@code /chat/completions}，否则补 {@code /v1/chat/completions}。
 */
public enum AiProviderPreset {

    DEEPSEEK("deepseek", "DeepSeek", "https://api.deepseek.com", "deepseek-chat"),

    ZHIPU("zhipu", "智谱", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash"),

    OPENAI("openai", "ChatGPT", "https://api.openai.com/v1", "gpt-4o-mini");

    private final String code;
    private final String label;
    private final String presetBaseUrl;
    private final String presetModel;

    AiProviderPreset(String code, String label, String presetBaseUrl, String presetModel) {
        this.code = code;
        this.label = label;
        this.presetBaseUrl = presetBaseUrl;
        this.presetModel = presetModel;
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    public String getPresetBaseUrl() {
        return presetBaseUrl;
    }

    public String getPresetModel() {
        return presetModel;
    }

    /**
     * 解析 provider 代码，<b>大小写与首尾空白都容忍</b>（{@code " ZHIPU "} → {@link #ZHIPU}）。
     *
     * @throws IllegalArgumentException 不在白名单里。消息里列出可选项，
     *         否则前端只能拿到一句"参数错误"，排查时得去翻代码。
     */
    public static AiProviderPreset of(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("provider 不能为空，可选值：deepseek / zhipu / openai");
        }
        String normalized = code.trim().toLowerCase();
        for (AiProviderPreset p : values()) {
            if (p.code.equals(normalized)) {
                return p;
            }
        }
        throw new IllegalArgumentException("不支持的 provider：" + code.trim()
                + "，可选值：deepseek / zhipu / openai");
    }

    /** 查不到就返回 null（用于"历史脏数据"这种不该抛异常的场景）。 */
    public static AiProviderPreset ofOrNull(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String normalized = code.trim().toLowerCase();
        for (AiProviderPreset p : values()) {
            if (p.code.equals(normalized)) {
                return p;
            }
        }
        return null;
    }
}
