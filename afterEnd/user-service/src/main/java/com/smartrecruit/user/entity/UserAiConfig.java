package com.smartrecruit.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 用户 AI 配置（T16/P2）：每用户一条，存用户自带的 DeepSeek API Key 与平台免费额度状态。
 *
 * <p><b>安全约定（改动前先读这段）</b>：
 * <ul>
 *   <li>{@link #apiKeyCipher} 存的是 AES/GCM 加密后的密文（Base64(IV‖密文)），
 *       <b>永远不存明文</b>；加解密只发生在 {@code KeyCipherService} 里。</li>
 *   <li>本类对象<b>不允许直接序列化返回给前端</b>（会把密文暴露出去），
 *       对外一律走 {@code AiConfigResponse} 的脱敏字段。</li>
 *   <li>任何日志都不要打印 {@link #apiKeyCipher} 与解密后的明文。</li>
 * </ul>
 *
 * <p>字段与表列的对应是显式写在 {@code @TableField} 里的：
 * {@code map-underscore-to-camel-case} 只负责下划线转驼峰，列名一旦被写成
 * 别名（例如 {@code AS tag_name}）就转不出 {@code skillName}——
 * T16/P1 踩过这个坑（{@code ScoringDataMapper} 别名写错导致字段恒为 null）。
 */
@Data
@TableName("user_ai_config")
public class UserAiConfig {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("user_id")
    private Long userId;

    @TableField("provider")
    private String provider;

    @TableField("base_url")
    private String baseUrl;

    @TableField("model")
    private String model;

    @TableField("api_key_cipher")
    private String apiKeyCipher;

    /** 0 = 不限。用户自带 Key 时默认不限；平台免费额度不看这个字段。 */
    @TableField("daily_quota")
    private Integer dailyQuota;

    @TableField("used_today")
    private Integer usedToday;

    /** 用于跨天重置 {@link #usedToday}。 */
    @TableField("last_used_date")
    private LocalDate lastUsedDate;

    /** 平台一次性免费额度：0 = 未用，1 = 已用。 */
    @TableField("free_used")
    private Integer freeUsed;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
