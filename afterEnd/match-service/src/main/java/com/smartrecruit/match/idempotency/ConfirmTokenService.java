package com.smartrecruit.match.idempotency;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

/** 签发采集端 apply-v2 凭证，绑定已认证的用户、岗位、发送文案和五分钟有效期。 */
@Component
public class ConfirmTokenService {

    static final long TTL_SECONDS = 300;
    static final String SECRET_ENV = "TSG_APPLY_TOKEN_SECRET";
    private final String secret;

    public ConfirmTokenService(@Value("${TSG_APPLY_TOKEN_SECRET:}") String secret) {
        this.secret = secret == null ? "" : secret.trim();
    }

    public String issue(Long userId, String jobUrl, String message) {
        return issue(userId, jobUrl, message, Instant.now().getEpochSecond() + TTL_SECONDS);
    }

    /** 入站同步（T231）凭证：只绑定"哪个站内用户"，两分钟有效。 */
    static final long INBOUND_TTL_SECONDS = 120;

    public String issueInbound(Long userId) {
        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException("缺少有效的 userId");
        }
        if (secret.isEmpty()) {
            throw new IllegalStateException("未配置 " + SECRET_ENV + "，无法签发入站同步 token");
        }
        long exp = Instant.now().getEpochSecond() + INBOUND_TTL_SECONDS;
        try {
            HexFormat hex = HexFormat.of();
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String input = "inbound-v1|" + userId + "|" + exp;
            return exp + "." + hex.formatHex(mac.doFinal(input.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 签发失败", e);
        }
    }

    String issue(Long userId, String jobUrl, String message, long exp) {
        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException("缺少有效的 userId");
        }
        if (jobUrl == null || jobUrl.isBlank() || message == null || message.isBlank()) {
            throw new IllegalArgumentException("岗位链接和确认文案不能为空");
        }
        if (secret.isEmpty()) {
            throw new IllegalStateException("未配置 " + SECRET_ENV + "，无法签发确认 token");
        }
        try {
            HexFormat hex = HexFormat.of();
            String digest = hex.formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(message.getBytes(StandardCharsets.UTF_8)));
            String input = "apply-v2|" + userId + "|" + jobUrl + "|" + digest + "|" + exp;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return exp + "." + hex.formatHex(mac.doFinal(input.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 签发失败", e);
        }
    }
}
