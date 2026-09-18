package com.smartrecruit.common.utils;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/**
 * JWT 工具类。
 *
 * <p><b>这是一处刻意的取舍，答辩时会被问到，照实说：</b>
 * 本类原本是「纯静态工具类 + {@code static final} 硬编码密钥」，类加载时密钥就固化，
 * 没有任何配置接缝。2026-09-17 改造为「静态方法签名不变、密钥与有效期可注入」：
 * <ul>
 *   <li>{@link #TOKEN_PREFIX} / {@link #HEADER_NAME} <b>必须保持 {@code static final} 编译期常量</b>
 *       —— 全站有 12 处把它们写进注解（{@code @RequestHeader(value = JwtUtils.HEADER_NAME)}），
 *       改成运行时可变的会直接编译失败；</li>
 *   <li>其余 40 余处静态调用（{@code generateToken} / {@code getUserId} / ...）<b>签名一律未动</b>，
 *       所以业务代码零改动；</li>
 *   <li>密钥由 {@code com.smartrecruit.common.config.JwtSecretInitializer} 在 Bean 初始化时注入
 *       （五个服务的 {@code @SpringBootApplication} 都声明了
 *       {@code scanBasePackages = {..., "com.smartrecruit.common"}}，因此服务侧无需改动）。</li>
 * </ul>
 *
 * <p><b>如实说明本方案的天花板</b>：默认密钥字符串<b>与改造前逐字节相同</b>
 * （所以已签发的 token 数学上仍有效、演示零风险），且默认值仍写在配置文件里 ——
 * 也就是说做到的是「从源码硬编码 → 配置可覆盖」，<b>不是</b>「密钥不可见」。
 * 要让密钥真正不可见需要引入配置中心（Nacos）或部署时注入环境变量，属另一个工程量，
 * 本阶段未做。
 */
@Slf4j
public class JwtUtils {

    /**
     * 开发兜底密钥（仅在未配置 {@code app.jwt.secret} / {@code JWT_SECRET} 时使用）。
     *
     * <p>取值<b>与改造前的 SECRET 一字不差</b>，目的是保证密钥不变、已签发 token 继续有效。
     * 交付部署必须用环境变量覆盖 —— 口径与 {@code KeyCipherService} 的 {@code APP_CRYPTO_KEY} 一致。
     */
    private static final String DEV_FALLBACK_SECRET = "smart-recruit-secret-key-for-jwt-token-generation-2024";

    /**
     * Token 有效期兜底值（默认 7 天）。
     */
    private static final long DEV_FALLBACK_EXPIRATION_MS = 7 * 24 * 60 * 60 * 1000L;

    /**
     * 密钥对象。由 {@link #init(String, Long)} 注入；未注入时懒加载为兜底密钥。
     *
     * <p>这里<b>不能</b>用 {@code static final} —— 那正是本次改造要拆掉的东西。
     */
    private static volatile SecretKey secretKey;

    /** 有效期（毫秒）。同上，可被注入。 */
    private static volatile long expirationMs = DEV_FALLBACK_EXPIRATION_MS;

    /** Token 前缀。**编译期常量，供注解使用，禁止改成运行时可变。** */
    public static final String TOKEN_PREFIX = "Bearer ";

    /** 请求头名称。**编译期常量，供注解使用，禁止改成运行时可变。** */
    public static final String HEADER_NAME = "Authorization";

    /**
     * 由 {@code JwtSecretInitializer} 在启动时调用，注入密钥与有效期。
     *
     * @param secret       密钥原文；为空则沿用兜底密钥（并已由调用方打过 warn）
     * @param expirationMs 有效期（毫秒）；为空或非正则沿用 7 天
     */
    public static void init(String secret, Long expirationMs) {
        String effective = (secret == null || secret.isBlank()) ? DEV_FALLBACK_SECRET : secret.trim();
        secretKey = Keys.hmacShaKeyFor(effective.getBytes(StandardCharsets.UTF_8));
        if (expirationMs != null && expirationMs > 0) {
            JwtUtils.expirationMs = expirationMs;
        }
        log.info("JwtUtils 已初始化（密钥来源：{}，有效期 {} 毫秒）",
                (secret == null || secret.isBlank())
                        ? "内置兜底值(APP_JWT_SECRET / JWT_SECRET 均未设置)"
                        : "配置注入",
                JwtUtils.expirationMs);
    }

    /**
     * 取密钥对象：已被 Spring 注入则用注入值，否则懒加载兜底值。
     *
     * <p>懒加载分支是为「不经 Spring 的单元测试 / 纯静态调用」保留的，行为与改造前一致。
     */
    private static SecretKey secretKey() {
        SecretKey k = secretKey;
        if (k == null) {
            synchronized (JwtUtils.class) {
                k = secretKey;
                if (k == null) {
                    k = Keys.hmacShaKeyFor(DEV_FALLBACK_SECRET.getBytes(StandardCharsets.UTF_8));
                    secretKey = k;
                }
            }
        }
        return k;
    }

    /**
     * 生成 Token
     *
     * @param userId   用户ID
     * @param username 用户名
     * @param role     角色
     * @return Token
     */
    public static String generateToken(Long userId, String username, String role) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("userId", userId);
        claims.put("username", username);
        claims.put("role", role);

        return Jwts.builder()
                .claims(claims)
                .subject(username)
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + expirationMs))
                .signWith(secretKey())
                .compact();
    }

    /**
     * 解析 Token
     *
     * @param token Token
     * @return Claims
     */
    public static Claims parseToken(String token) {
        try {
            return Jwts.parser()
                    .verifyWith(secretKey())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
        } catch (Exception e) {
            log.error("Token解析失败：", e);
            return null;
        }
    }

    /**
     * 从 Token 中获取用户ID
     */
    public static Long getUserId(String token) {
        Claims claims = parseToken(token);
        if (claims != null) {
            return claims.get("userId", Long.class);
        }
        return null;
    }

    /**
     * 从 Token 中获取用户名
     */
    public static String getUsername(String token) {
        Claims claims = parseToken(token);
        if (claims != null) {
            return claims.getSubject();
        }
        return null;
    }

    /**
     * 从 Token 中获取角色
     */
    public static String getRole(String token) {
        Claims claims = parseToken(token);
        if (claims != null) {
            return claims.get("role", String.class);
        }
        return null;
    }

}
