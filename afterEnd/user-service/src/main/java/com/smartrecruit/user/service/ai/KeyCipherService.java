package com.smartrecruit.user.service.ai;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 用户 API Key 的加解密与脱敏（T16/P2）。
 *
 * <p><b>为什么是 AES/GCM</b>：GCM 是带认证的加密（AEAD），密文被篡改会在解密时直接抛异常，
 * 而不是悄悄解出一段垃圾。这些能力全部由 JDK 自带（{@code javax.crypto}）提供，
 * <b>没有引入任何第三方加解密库</b>（铁律：不装新依赖）。
 *
 * <p><b>存储格式</b>：{@code Base64( IV(12字节) ‖ GCM密文 ‖ 128位认证标签 )}，
 * 单字段即可自洽，不额外占列。<b>每次加密都随机生成 IV</b>——
 * GCM 下 IV 复用会直接摧毁机密性，这是必须守住的点。
 *
 * <p><b>密钥来源</b>：配置项 {@code app.crypto.key}（环境变量 {@code APP_CRYPTO_KEY}）。
 * 无论配置多长，都先做一次 SHA-256 派生成 256 位密钥，
 * 这样运维不用去凑"16/24/32 字节"这种别扭的长度。
 *
 * <p><b>未配置时的行为</b>：退化为内置的开发兜底密钥，并在启动日志里 WARN。
 * 这不是"安全的默认值"，只是让本地开发/答辩演示不用先配环境变量。
 * <b>交付部署必须用 APP_CRYPTO_KEY 覆盖</b>，否则任何拿到代码的人都能解密用户 Key。
 */
@Slf4j
@Component
public class KeyCipherService {

    /** 开发兜底密钥。它只用于本地跑通，不是秘密，也不该被当成秘密。 */
    private static final String DEV_FALLBACK_KEY = "t16-local-dev-only-crypto-key-please-override";

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;
    private static final int TAG_LENGTH_BIT = 128;
    private static final String MASK = "****";

    private final SecretKeySpec secretKey;

    public KeyCipherService(@Value("${app.crypto.key:}") String configuredKey) {
        boolean blank = configuredKey == null || configuredKey.isBlank();
        this.secretKey = deriveKey(blank ? DEV_FALLBACK_KEY : configuredKey.trim());

        if (blank) {
            log.warn("app.crypto.key 未配置，正在使用内置的开发兜底密钥加密用户 API Key。"
                    + "交付/部署前请通过环境变量 APP_CRYPTO_KEY 配置独立密钥，"
                    + "否则任何拿到这份代码的人都能解密库里的用户 Key。");
        } else {
            // 只报"配好了"，绝不回显密钥本身。
            log.info("app.crypto.key 已配置，用户 API Key 的 AES/GCM 加解密就绪（密钥不落日志）。");
        }
    }

    /**
     * 加密明文 Key，返回 {@code Base64(IV ‖ 密文+标签)}。
     *
     * <p>入参为空时返回 null（表示"没有 Key"），而不是加密一个空串——
     * 否则库里会出现"看似有 Key、实际是空"的记录，配额判定会被带偏。
     */
    public String encrypt(String plainText) {
        if (plainText == null || plainText.isBlank()) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            new SecureRandom().nextBytes(iv);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH_BIT, iv));
            byte[] cipherText = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));

            byte[] combined = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(cipherText, 0, combined, iv.length, cipherText.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            // 异常里不要带明文。e.getMessage() 对 GCM 而言不含明文。
            log.error("加密用户 API Key 失败，请检查 app.crypto.key 配置是否变更过");
            throw new IllegalStateException("加密用户 API Key 失败", e);
        }
    }

    /**
     * 解密。失败时抛 {@link IllegalStateException}，由调用方转成"Key 不可用"的降级提示，
     * 绝不让异常穿透成 500 白屏。
     *
     * <p>解不开的最常见原因是 {@code app.crypto.key} 被换过：旧密文用新密钥解不出来。
     * 这种情况用户重新填一次 Key 即可，不需要数据迁移（需求书 4.5 的口径）。
     */
    public String decrypt(String cipherText) {
        if (cipherText == null || cipherText.isBlank()) {
            return null;
        }
        try {
            byte[] combined = Base64.getDecoder().decode(cipherText);
            if (combined.length <= IV_LENGTH) {
                throw new IllegalArgumentException("密文长度不合法");
            }
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, IV_LENGTH);
            byte[] real = new byte[combined.length - IV_LENGTH];
            System.arraycopy(combined, IV_LENGTH, real, 0, real.length);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH_BIT, iv));
            return new String(cipher.doFinal(real), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.error("解密用户 API Key 失败（通常是 app.crypto.key 被更换过，需要用户重新填写）");
            throw new IllegalStateException("解密用户 API Key 失败", e);
        }
    }

    /**
     * 脱敏：{@code sk-abcdefghijklmn} → {@code sk-****lmn}。
     *
     * <p>任何对外响应只能出现这个函数的产物。
     * 太短的串（≤8）一律全遮，避免"脱敏"变成泄露。
     */
    public static String mask(String plainKey) {
        if (plainKey == null || plainKey.isBlank()) {
            return null;
        }
        String k = plainKey.trim();
        if (k.length() <= 8) {
            return MASK;
        }
        return k.substring(0, 3) + MASK + k.substring(k.length() - 4);
    }

    private static SecretKeySpec deriveKey(String material) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(digest, "AES");
        } catch (Exception e) {
            throw new IllegalStateException("派生加密密钥失败", e);
        }
    }
}
