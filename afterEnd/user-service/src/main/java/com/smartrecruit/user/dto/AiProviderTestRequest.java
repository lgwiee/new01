package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * {@code POST /api/user/ai-config/provider/test} 的请求体（T98）。
 *
 * <p>支持"先测再存"：{@link #apiKey} 非空时用它测；留空则用该通道已保存的 Key
 * （此时前端不需要回填明文）。三者都没填时，仅 DeepSeek 通道会退回平台内置 Key。
 */
@Data
public class AiProviderTestRequest {

    /** 必填：deepseek / zhipu / openai。 */
    private String provider;

    /** 待测试的 Key；留空表示用已保存的 Key。 */
    private String apiKey;

    /** 可选，覆盖该通道已保存的 baseUrl。 */
    private String baseUrl;

    /** 可选，覆盖该通道已保存的 model。 */
    private String model;
}
