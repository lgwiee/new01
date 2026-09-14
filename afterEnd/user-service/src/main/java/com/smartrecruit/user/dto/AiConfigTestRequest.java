package com.smartrecruit.user.dto;

import lombok.Data;

/**
 * {@code POST /api/user/ai-config/test} 的请求体。
 *
 * <p>允许"先测再存"：{@link #apiKey} 非空时用它测；留空/为 null 时
 * 用库里已保存的那个 Key 测（此时前端不需要回填明文）。
 */
@Data
public class AiConfigTestRequest {

    /** 待测试的 Key；留空表示用已保存的 Key。 */
    private String apiKey;

    /** 可选，覆盖默认 baseUrl。 */
    private String baseUrl;

    /** 可选，覆盖默认 model。 */
    private String model;
}
