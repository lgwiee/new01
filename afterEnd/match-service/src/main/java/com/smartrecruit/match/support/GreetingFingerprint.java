package com.smartrecruit.match.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 投递文案的指纹（T222 ②）。
 *
 * <p><b>算法口径</b>：{@code SHA-256(UTF-8 bytes of greeting)}，输出 <b>64 位 hex 小写</b>。
 * 前端用 Web Crypto（{@code crypto.subtle.digest('SHA-256', ...)}）算同一份指纹，
 * 两边必须逐字节一致 —— 差异只可能来自两处：字符编码（必须 UTF-8）与
 * 大小写（统一小写）。这两点就是本类存在的理由，
 * 也写在 {@code frontEnd/src/views/seeker/ApplyQueue.vue} 的注释里。
 *
 * <p><b>为什么指纹不能代替逐字比对</b>：指纹只能证明"这份文本没被改过"，
 * 不能证明"这份文本就是库里那份"。两者要一起做：
 * <ol>
 *   <li>{@code hash(greeting) == greetingHash} → 请求体自洽（见 {@link #matches}）；</li>
 *   <li>{@code greeting.trim() == 库内 greeting.trim()} → 用户看到的就是要发的那一份。</li>
 * </ol>
 * 第 2 步不能用指纹代替：库里的文案没有预先算好的指纹可存（改文案的入口有好几个），
 * 而"现算一遍库里的再去比指纹"与直接比文本等价，后者还少一次误报。
 */
public final class GreetingFingerprint {

    private GreetingFingerprint() {
    }

    /** {@code SHA-256(text)} 的 hex 小写；{@code text} 为 null 时按空串处理（不会返回 null）。 */
    public static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] raw = digest.digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(raw.length * 2);
            for (byte b : raw) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            // SHA-256 是 JDK 必带算法，走到这里说明运行环境坏了 —— 不能静默返回空串
            // （那会让"指纹不一致"退化成"永远不一致"，用户永远发不出去）。
            throw new IllegalStateException("计算文案指纹失败", e);
        }
    }

    /**
     * 请求体自洽校验：{@code greetingHash} 是否就是 {@code greeting} 的指纹。
     *
     * <p>比对时<b>忽略大小写</b>：前端某些实现（或人工调试脚本）会给大写 hex。
     * 指纹的大小写不是安全属性，真正的一致性来自第 2 步的逐字比对，
     * 所以这里宽容一点，避免为一个大写字母把正常发送挡掉。
     */
    public static boolean matches(String greeting, String greetingHash) {
        if (greetingHash == null || greetingHash.isBlank()) {
            return false;
        }
        return sha256Hex(greeting).equalsIgnoreCase(greetingHash.trim());
    }
}
