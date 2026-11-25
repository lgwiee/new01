package com.smartrecruit.match.idempotency;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * T221「确认发送」的 token 签发器（契约 §1 token 算法）。
 *
 * <p><b>算法（与采集端 {@code api_server.py:_verify_confirm_token} 逐字节一致）</b>：
 * <pre>
 *   exp      = 当前 unix 秒 + 300          // 5 分钟有效
 *   signStr  = userId + "|" + jobUrl + "|" + exp   // T222：userId 进签名串
 *   sig      = HmacSHA256(secret, signStr) 的 hex 小写
 *   token    = exp + "." + sig
 *   secret   = 环境变量 TSG_APPLY_TOKEN_SECRET
 * </pre>
 *
 * <p><b>T222 为什么把 userId 放进签名串</b>：多个应用用户共用同一个采集器时，
 * 采集器原先只按 jobUrl 判重（全局去重），而 token 里没有任何"这一次是<b>谁</b>要发"的信息。
 * 后果有两个：① 回执无法证明"此前那条发送属于当前应用用户"；② 用户 A 拿到的 token
 * 在语义上等于"允许对这条链接发一次"，谁拿着都能用。把 userId 签进去之后，
 * token 绑定的是<b>(谁, 对哪个岗位, 到什么时候)</b> 三元组，
 * 采集端也就能按 {@code (userId, jobUrl)} 去重（不再互相挤占）。
 * <b>旧签名（{@code jobUrl|exp}）会被采集端直接 403</b> —— 两端必须同时上线，改完要重启 match-service。
 *
 * <p><b>为什么从"内存 UUID + queueId 绑定"改成无状态 HMAC</b>：采集端是独立进程，
 * 它只认上面这套签名格式 —— 它拿不到 Java 进程内存里的 UUID，也认不出
 * {@code issue(queueId)} 签出来的 token。旧方案下采集端会一律 403「token 格式错误」。
 * 现在 token 由服务端当场签发、<b>不落库、不复用、不缓存</b>：过期靠 exp，
 * 防重放靠采集端的 24h 发送记录（{@code TSG_APPLY_SENT_FILE}）。
 *
 * <p><b>最关键的字节坑</b>：采集端用 {@code _APPLY_SECRET.encode()} —— 把 48 位 hex
 * 环境变量当 UTF-8 <b>字符串</b>做 key，<b>不是</b> {@code bytes.fromhex()}。
 * 这里必须 {@code secret.getBytes(UTF_8)}；解成 24 字节会全 403。
 */
@Slf4j
@Component
public class ConfirmTokenService {

    /** 有效期（秒），与采集端约定的 5 分钟。 */
    static final long TTL_SECONDS = 300;

    /** 环境变量名（Spring relaxed binding 从系统环境变量读）。 */
    static final String SECRET_ENV = "TSG_APPLY_TOKEN_SECRET";

    private final String secret;

    /** Spring 用：注入环境变量；没配就是空串，签发时会明确报错而不是签个必 403 的 token。 */
    public ConfirmTokenService(@Value("${TSG_APPLY_TOKEN_SECRET:}") String secret) {
        this.secret = secret == null ? "" : secret.trim();
    }

    /** 兼容旧的单测无参构造（从真实环境变量读）；生产永远走上面的注入构造。 */
    public ConfirmTokenService() {
        this(System.getenv(SECRET_ENV));
    }

    /** 当前时间 + 300 秒的 unix 秒；单独抽出便于单测注入固定时间。 */
    long currentExp() {
        return Instant.now().getEpochSecond() + TTL_SECONDS;
    }

    /**
     * 为「某个用户对某个岗位」签发一次性 token（用当前时间）。
     *
     * @param userId 登录用户 id（<b>必须来自服务端解析的 Authorization</b>，
     *               不能用请求体里用户自报的值 —— 那等于让调用方自己决定替谁发送）
     * @throws IllegalStateException 没配 secret —— 宁可当场失败，也不发必被 403 的 token
     */
    public String issue(Long userId, String jobUrl) {
        return issue(userId, jobUrl, currentExp());
    }

    /** 用指定 exp 签发：给单测复现固定向量用。 */
    String issue(Long userId, String jobUrl, long exp) {
        if (userId == null) {
            throw new IllegalArgumentException("userId 为空，无法签发确认 token");
        }
        if (jobUrl == null || jobUrl.isBlank()) {
            throw new IllegalArgumentException("jobUrl 为空，无法签发确认 token");
        }
        if (secret.isEmpty()) {
            throw new IllegalStateException(
                    "未配置 " + SECRET_ENV + "，无法签发确认 token；请在用户级环境变量设置后重启 match-service");
        }
        // T222 契约：userId 在最前面，用 '|' 分隔，与采集端 signStr 拼法逐字一致
        String signStr = userId + "|" + jobUrl + "|" + exp;
        return exp + "." + hmacSha256Hex(signStr);
    }

    private String hmacSha256Hex(String signStr) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            // 关键：字符串字节，不是 bytes.fromhex —— 与采集端 _APPLY_SECRET.encode() 对齐
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal(signStr.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(raw.length * 2);
            for (byte b : raw) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 签发失败", e);
        }
    }
}
