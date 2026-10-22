package com.smartrecruit.user.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

/**
 * 单个 provider 通道的对外视图（T98）。
 *
 * <p><b>只回脱敏值</b>：{@link #apiKeyMasked} 形如 {@code sk-****884a}，
 * 密文与明文都不出现在任何响应里。
 *
 * <p>字段是"数据库行 + 预设"合并后的结果：用户没配过某家时也会返回一条
 * （{@code hasKey=false} + 预设的 baseUrl/model），这样前端三张卡永远有稳定结构，
 * 不用靠"数组里有没有这一项"来判断该不该渲染。
 */
@Getter
@Setter
public class AiProviderView {

    /** {@code deepseek} / {@code zhipu} / {@code openai}。 */
    private String provider;

    /** 展示名，由后端给（DeepSeek / 智谱 / ChatGPT），前后端不各维护一份。 */
    private String label;

    /** 实际生效的 Base URL（用户改过就是用户的，没配过就是预设）。 */
    private String baseUrl;

    /** 实际生效的模型名。 */
    private String model;

    /** 该通道是否已保存 Key。 */
    private boolean hasKey;

    /** 脱敏 Key，未配置为 null。 */
    private String apiKeyMasked;

    /** 是否启用（停用的通道不参与调用）。 */
    private boolean enabled;

    /**
     * 是否默认通道。
     *
     * <p>手写 getter 并显式标注 {@code @JsonProperty("isDefault")}：
     * Jackson 对 {@code isDefault()} 这种 getter 默认推导出的属性名是 {@code default}，
     * 与契约里的 {@code isDefault} 不一致，前端读 {@code p.isDefault} 会恒为 undefined。
     * 这是 boolean 字段名以 is 开头时必踩的坑。
     */
    private boolean isDefault;

    /** 预设 Base URL（前端做 placeholder，同时提示"推荐值长什么样"）。 */
    private String presetBaseUrl;

    /** 预设模型名。 */
    private String presetModel;

    @JsonProperty("isDefault")
    public boolean isDefault() {
        return isDefault;
    }
}
