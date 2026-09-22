package com.smartrecruit.common.security;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;

/**
 * 「从 Authorization 头里读出我是谁」的唯一实现（T56）。
 *
 * <p><b>为什么要有它</b>：T51/T54 之后，同样的四行代码（去 {@code "Bearer "} 前缀 →
 * 解 userId → 解 role → 判管理员）已经散落在三处 ——
 * {@code common/security/AdminOnlyAuthFilter}、{@code resume-service/ResumeController}、
 * {@code match-service/MatchController}。T56 还要在 resume / match 里再加 6 个端点，
 * 照抄就是第 4、第 5 份。将来改一次口径（比如管理员角色值从 "1" 变成枚举）
 * 要翻五个文件，漏一个就是一处新暴露面。所以这里收成<b>一份</b>，其余全是转调。
 *
 * <p><b>这里只做「解析」，不做「拦截」</b>：
 * 需不需要拦、拦了返回 401 还是 403，那是调用方的职责
 * （Filter 层返回真 HTTP 401/403；Controller 层返回 HTTP 200 + {@code body.code}）。
 * 本类刻意不替调用方做决定，否则又把两种口径混到一个类里了。
 *
 * <p><b>为什么解析失败返回 null 而不是抛异常</b>：
 * 三处调用方里有两处（/{@code explain} 这类增强接口）需要"没登录就温和降级"，
 * 抛异常会逼得它们各自写 try-catch。{@code JwtUtils} 自身解析失败返回 null，
 * 这里沿用同一口径。
 */
public final class TokenAuth {

    private TokenAuth() {
    }

    /**
     * 去掉 {@code "Bearer "} 前缀。
     *
     * @param rawHeader 原始的 {@code Authorization} 头，允许为 null / 空白 / 不带前缀
     * @return 裸 token；入参无内容时返回 null
     */
    public static String resolveToken(String rawHeader) {
        if (rawHeader == null || rawHeader.isBlank()) {
            return null;
        }
        String token = rawHeader.trim();
        if (token.startsWith(JwtUtils.TOKEN_PREFIX)) {
            return token.substring(JwtUtils.TOKEN_PREFIX.length());
        }
        return token;
    }

    /** 从 {@code Authorization} 头解析 userId；取不到返回 null（意味着"没登录"）。 */
    public static Long userId(String rawHeader) {
        String token = resolveToken(rawHeader);
        return token == null ? null : JwtUtils.getUserId(token);
    }

    /** 从 {@code Authorization} 头解析 role；取不到返回 null。 */
    public static String role(String rawHeader) {
        String token = resolveToken(rawHeader);
        return token == null ? null : JwtUtils.getRole(token);
    }

    /** token 里的 role 是否为管理员。与 {@link AdminOnlyAuthFilter#ADMIN_ROLE} 同一个值。 */
    public static boolean isAdmin(String rawHeader) {
        return AdminOnlyAuthFilter.ADMIN_ROLE.equals(role(rawHeader));
    }

    /** 「没登录」的统一返回体：业务码 401（Controller 层口径，HTTP 仍为 200）。 */
    public static <T> Result<T> unauthorized() {
        return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
    }

    /** 「身份不对」的统一返回体：业务码 403。 */
    public static <T> Result<T> forbidden() {
        return Result.error(ResultCode.FORBIDDEN.getCode(), ResultCode.FORBIDDEN.getMessage());
    }
}
