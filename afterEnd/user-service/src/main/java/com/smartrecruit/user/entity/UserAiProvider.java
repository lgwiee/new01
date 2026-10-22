package com.smartrecruit.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户的多 Provider AI 通道（T98）：每用户 × 每 provider 一行。
 *
 * <h3>为什么另起一张表，而不是把 user_ai_config 改成多行</h3>
 * {@code user_ai_config} 上挂着 {@code uk_user_id}（一用户一行），而额度状态
 * （{@code free_used / used_today / daily_quota / last_used_date}）本来就是"每用户一份"、
 * 与"哪家服务商"无关。硬拆成多行会让额度计数出现"N 份副本"的歧义。
 * 所以职责切开：<b>本表只管凭证与上游地址，额度仍留在 user_ai_config</b>。
 *
 * <h3>安全约定（与 {@link UserAiConfig} 同一套，改动前先读）</h3>
 * <ul>
 *   <li>{@link #apiKeyCipher} 是 {@code KeyCipherService} 加密后的
 *       {@code Base64(IV‖GCM密文)}，<b>永远不存明文</b>；</li>
 *   <li>本类对象<b>不直接序列化给前端</b>，对外走 {@code AiProviderView} 的脱敏字段；</li>
 *   <li>任何日志都不打印密文与明文。</li>
 * </ul>
 */
@Data
@TableName("user_ai_provider")
public class UserAiProvider {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("user_id")
    private Long userId;

    /** {@code deepseek} / {@code zhipu} / {@code openai}，取值见 {@code AiProviderPreset}。 */
    @TableField("provider")
    private String provider;

    @TableField("base_url")
    private String baseUrl;

    @TableField("model")
    private String model;

    /** 加密后的 Key；NULL = 该通道未配置 Key。 */
    @TableField("api_key_cipher")
    private String apiKeyCipher;

    /** 0 = 停用（不参与调用），1 = 启用。 */
    @TableField("enabled")
    private Integer enabled;

    /**
     * 1 = 当前默认通道。<b>同一用户最多一行=1</b>：
     * 库上没有条件唯一索引（MySQL 8 不支持带条件的唯一索引），
     * 只能由 {@code UserAiProviderService#setDefault} 用"先清零再置一"的事务保证。
     */
    @TableField("is_default")
    private Integer isDefault;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
