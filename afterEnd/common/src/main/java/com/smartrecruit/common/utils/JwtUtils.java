package com.smartrecruit.common.utils;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;

import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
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
 * <p><b>如实说明本方案的边界</b>：
 * <ul>
 *   <li>做到的是「密钥靠<b>部署时注入</b>，源码里<b>不再有</b>任何可用密钥」，
 *       不是「密钥不可见」—— 它仍以环境变量形式存在于宿主机。</li>
 *   <li>要真正"<b>连开发者也看不到</b>"需要配置中心（Nacos Config）或部署平台注入，
 *       属另一个工程量，本阶段未做，答辩口径见 {@code afterEnd/部署必配项.md} §3。</li>
 * </ul>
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
     * HS256 的密钥长度下限：256 bit = 32 字节。
     *
     * <p>与 {@code test-resume/gen_token.py} 的 {@code MIN_SECRET_BYTES} 同名常量逐一对齐，
     * 两边口径必须一致 —— 否则会出现"脚本签得出来、服务端验不过"的诡异现象。
     * 之前只靠 JJWT 的 {@code WeakKeyException} 兜底（英文报错、且不告诉你怎么修），
     * 现在在 {@link #init} 里显式校验并给出可执行的中文错误信息。
     */
    private static final int MIN_SECRET_BYTES = 32;

    /**
     * 密钥对象。由 {@link #init(String, Long)} 注入；**未注入时为 {@code null}**
     * （旧表述"懒加载兜底密钥"已于 2026-09-22 失效，取而代之的是 {@link #secretKey()} 抛异常）。
     *
     * <p><b>关于 {@code volatile}</b>：只有一个写入点（启动时的 {@code init}），
     * 写完由 volatile 变量一次性发布，读者拿到的必然是一个完整构造好的
     * {@code SecretKeySpec}（不可变对象）⇒ 这里不需要锁、也不需要 double-checked locking。
     * 2026-09-22 去掉 {@code synchronized} 块之后，这层推导仍然成立。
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
        String trimmed = secret.trim();
        byte[] keyBytes = trimmed.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "JWT 密钥太短：只有 " + keyBytes.length + " 字节，"
                            + "HS256 要求 ≥ " + MIN_SECRET_BYTES + " 字节（" + (MIN_SECRET_BYTES * 8) + " bit），"
                            + "拒绝启动。\n"
                            + "  为什么设下限：短密钥可被暴力枚举/彩虹表还原，"
                            + "只是把'写死在源码里的公开密钥'换成了'猜得出来的弱密钥'，风险同构。\n"
                            + "    顺便说明：不设这条时，JJWT 会抛一个英文的 WeakKeyException，"
                            + "翻不到根因也看不出该怎么做；这里提前拦下并给出可执行的命令。\n"
                            + "  修法：换一把 ≥ " + MIN_SECRET_BYTES + " 字节的随机密钥（推荐 32 字节随机 → 64 个十六进制字符）：\n"
                            + "    $b = New-Object byte[] 32; [System.Security.Cryptography.RandomNumberGenerator]::Fill($b);\n"
                            + "    $env:APP_JWT_SECRET = (($b | ForEach-Object { $_.ToString('x2') }) -join '')\n"
                            + "    注意：改密钥会作废所有已签发的 token，所有用户（含前端 localStorage）需要重新登录。");
        }
        SecretKey nextKey = Keys.hmacShaKeyFor(keyBytes);

        // ── 防「进程内二次注入」：不允许用一个**不同的**密钥覆盖已经生效的那把 ──
        // 这条是 2026-09-22 复审补的。删掉兜底常量之后，init() 仍然是 public static
        // 且可重复调用 ⇒ 进程里任何一段代码（甚至一个后加的接口/定时任务）只要调用
        // JwtUtils.init('我知道的密钥', null)，这个 JVM 从此就会接受用那把密钥签的 token。
        // 也就是说"没有人能拿到可预测的密钥"这件事当时只对了一半。
        // 注意比对的是**字节**（一把相同的密钥重复 init 仍然放行）⇒ DevTools 重启、
        // 同一个 JVM 里创建多个 Spring 上下文等场景都不受影响。
        SecretKey previousKey = secretKey;
        if (previousKey != null && !Arrays.equals(previousKey.getEncoded(), nextKey.getEncoded())) {
            throw new IllegalStateException(
                    "拒绝重复初始化 JwtUtils：本进程已经注入过一把不同的 JWT 密钥。\n"
                            + "  为什么拦：允许覆盖等于给进程留了一条'运行时换锁'的路径 —— 任何能执行到 "
                            + "JwtUtils.init(...) 的代码都能把签发/校验密钥换成它知道的值。\n"
                            + "  正常情况不会发生：Spring 下由 JwtSecretInitializer 在启动时注入一次，"
                            + "全项目也只有这一处调用（已全仓核对）。出现这条说明有人在业务代码里调了 init。");
        }
        secretKey = nextKey;
        if (expirationMs != null && expirationMs > 0) {
            JwtUtils.expirationMs = expirationMs;
        }
        log.info("JwtUtils 已初始化（密钥由配置注入，长度 {} 字节；有效期 {} 毫秒）",
                keyBytes.length, JwtUtils.expirationMs);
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
        // 先把「配置/启动错误」和「token 本身不对」区分开。
        // 不改返回值（仍然 null ⇒ 上游一律按"未登录/无效凭证"拒绝，行为与改前一致），
        // 只是把日志报错的话说清楚：改前的现象是"带 token 的请求莫名 401 + 一句 parse 失败"，
        // 翻半天才发现是 JwtUtils 压根没被初始化。
        if (secretKey == null) {
            log.error("JwtUtils 尚未初始化，无法校验任何 token —— 这是**配置/启动错误**，"
                            + "不是 token 无效。请核对两点：\n"
                            + "  1. 本服务的 @SpringBootApplication 是否扫到 common"
                            + "（scanBasePackages 需含 \"com.smartrecruit.common\"，否则 JwtSecretInitializer 不会被加载）；\n"
                            + "  2. 环境变量 APP_JWT_SECRET 是否已设置且非空（缺失时服务本应在启动阶段就失败）。",
                    new IllegalStateException("JwtUtils 未初始化（此处仅为留下调用栈，便于定位是谁在校验）"));
            return null;
        }
        try {
            return Jwts.parser()
                    .verifyWith(secretKey())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
        } catch (Exception e) {
            log.error("Token 解析/校验失败（签名不匹配或已过期，按未登录处理）：", e);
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

    /** Authenticates this internal write and its exact body for 90 seconds. */
    public static String signSearchJobIngest(byte[] body) {
        long expires = Instant.now().getEpochSecond() + 90;
        return expires + "." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(searchJobIngestMac(expires, body));
    }

    public static boolean verifySearchJobIngest(String signature, byte[] body) {
        if (signature == null || signature.length() > 64) {
            return false;
        }
        int separator = signature.indexOf('.');
        if (separator < 1) {
            return false;
        }
        try {
            long expires = Long.parseLong(signature.substring(0, separator));
            long now = Instant.now().getEpochSecond();
            if (expires < now || expires > now + 120) {
                return false;
            }
            byte[] supplied = Base64.getUrlDecoder().decode(signature.substring(separator + 1));
            return MessageDigest.isEqual(searchJobIngestMac(expires, body), supplied);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] searchJobIngestMac(long expires, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secretKey().getEncoded(), "HmacSHA256"));
            mac.update(("smartrecruit:search-job-ingest:v1\n" + expires + "\n").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(body);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("无法签署内部岗位入库请求", e);
        }
    }

}
