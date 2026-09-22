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
     * ⛔ 2026-09-22 已删除的「开发兜底密钥」。
     *
     * <p>原值 {@code "smart-recruit-secret-key-for-jwt-token-generation-2024"} 写死在本文件里，
     * 未配置 {@code app.jwt.secret} / {@code JWT_SECRET} 时会被用来签发与校验 token。
     *
     * <p><b>为什么必须删掉</b>：**这份源码本身就是交付物**。任何人拿到它，
     * 就能用这把公开密钥自铸一个 {@code role=1} 的 token。
     * 2026-09-22 实测证实过：当时 `/api/admin/dashboard`、`/api/user/list`、
     * `/api/job/crawl-summary` 三个接口对该伪造 token **全部放行 HTTP 200** ——
     * 也就是说 T51/T54/T56 加的全部鉴权校验都可以被这样绕过去。
     *
     * <p>现在改为：**密钥没配置就直接启动失败**（见 {@link #init} 与
     * {@code JwtSecretInitializer}）。宁可起不来，也不要带着一把公开的钥匙静默运行 ——
     * "配了但没生效"和"没配却以为配了"这两种情况，都必须在启动时立刻暴露。
     */

    /**
     * Token 有效期兜底值（默认 7 天）。
     *
     * <p>注意：这是**有效期**的默认值，与密钥无关，保留它是安全的 ——
     * 有效期公开不会让人伪造出合法 token。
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
     * <p>⛔ 2026-09-22 起：**{@code secret} 为空不再回退到兜底值，而是直接抛异常**。
     * 理由见上面被删掉的 {@code DEV_FALLBACK_SECRET} 的说明 ——
     * 带着一把写在源码里的公开密钥运行，等于所有鉴权都可被伪造绕过。
     *
     * @param secret       密钥原文；**为空即失败**（不再有兜底）
     * @param expirationMs 有效期（毫秒）；为空或非正则沿用 7 天
     * @throws IllegalStateException 未配置密钥时抛出，使应用启动失败
     */
    public static void init(String secret, Long expirationMs) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "JWT 密钥未配置：环境变量 APP_JWT_SECRET / JWT_SECRET 都没设，"
                            + "拒绝启动。\n"
                            + "  为什么不能有默认值：JwtUtils 的源码就是交付物本身，"
                            + "任何写死在源码里的密钥都等于公开 —— 拿到代码的人可以自铸 role=1 的 token，"
                            + "绕过全部鉴权校验（2026-09-22 已实测复现）。\n"
                            + "  修法（任选其一）：\n"
                            + "    用户级持久化： [Environment]::SetEnvironmentVariable('APP_JWT_SECRET', '<强随机密钥>', 'User')\n"
                            + "    仅本次进程：   $env:APP_JWT_SECRET = '<强随机密钥>'\n"
                            + "    然后重启服务。生成密钥示例：\n"
                            + "      $b = New-Object byte[] 32; [System.Security.Cryptography.RandomNumberGenerator]::Fill($b);\n"
                            + "      ($b | ForEach-Object { $_.ToString('x2') }) -join ''");
        }
        secretKey = Keys.hmacShaKeyFor(secret.trim().getBytes(StandardCharsets.UTF_8));
        if (expirationMs != null && expirationMs > 0) {
            JwtUtils.expirationMs = expirationMs;
        }
        log.info("JwtUtils 已初始化（密钥由配置注入，长度 {}；有效期 {} 毫秒）",
                secret.trim().length(), JwtUtils.expirationMs);
    }

    /**
     * 取密钥对象。
     *
     * <p>⛔ 2026-09-22 起：**未注入即抛异常**（原先是懒加载兜底值）。
     * 这条分支主要防"绕过 Spring 直接用静态方法"的场景（单元测试、临时脚本）——
     * 那种场景同样不该拿到一把公开密钥。
     */
    private static SecretKey secretKey() {
        SecretKey k = secretKey;
        if (k == null) {
            throw new IllegalStateException(
                    "JwtUtils 尚未初始化：请先调用 JwtUtils.init(secret, expirationMs) 注入密钥"
                            + "（Spring 环境下由 JwtSecretInitializer 在启动时完成）。"
                            + "故意不再提供兜底密钥 —— 详见 JwtUtils 中 DEV_FALLBACK_SECRET 的说明。");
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
