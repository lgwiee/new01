package com.smartrecruit.common.utils;

/**
 * 密码强度口径（T174）。
 *
 * <h3>为什么要单独抽成一个类，而不是在两处各写一遍</h3>
 * 改前这条规则只存在于 {@code UserServiceImpl#changePassword}（"6~64 位"）。
 * T174 的「用验证码票改密码」是<b>第二条</b>写密码的路径，它拿不到旧密码
 * （用户正是忘了密码才来走这条路），所以不能直接调 {@code changePassword}。
 * <p>若照抄一遍 {@code if (len < 6)} / {@code if (len > 64)}，两条路的阈值与文案就会各走各的：
 * 个人中心能改的密码、找回密码改不了（或反过来），而这种不一致<b>不会报错</b>，
 * 只在用户换了个入口时莫名其妙地失败一次。抽到这里之后，"同口径"由<b>同一个方法</b>保证，
 * 而不是靠两处注释互相提醒。
 *
 * <h3>为什么抛 {@code IllegalArgumentException}</h3>
 * 与改前的行为<b>逐字一致</b>：{@code GlobalExceptionHandler#handleIllegalArgumentException}
 * 会把它翻成 {@code code=400} + 原消息，前端直接显示这句话。
 * 换成 {@code BusinessException} 会多一种"业务码"出来，但对外表现完全相同，
 * 属于无收益的契约变更 —— 不动。
 *
 * <h3>计数口径</h3>
 * 用 {@link String#length()}（UTF-16 code unit），与改前的 {@code newPassword.length()} 相同。
 * 换言之：一个 emoji 算 2 位。这条不"修正"——修了就等于放宽/收紧了既有账号的密码规则，
 * 而密码只在写入时校验，改口径会让老密码与新输入的判定不一致。
 */
public final class PasswordPolicy {

    /** 最短长度。改前 {@code UserServiceImpl:383} 写死的就是 6。 */
    public static final int MIN_LENGTH = 6;

    /** 最长长度。改前 {@code UserServiceImpl:386} 写死的就是 64（BCrypt 只看前 72 字节，也不建议超长）。 */
    public static final int MAX_LENGTH = 64;

    private PasswordPolicy() {
    }

    /**
     * 校验密码长度是否达标，不达标抛 {@link IllegalArgumentException}（→ 400）。
     *
     * <p><b>null 走"太短"这一支</b>：改前 {@code newPassword == null || length < 6}
     * 也是同一个分支、同一句文案，保持原样。调用方（控制器/服务）因此不用再判空。
     */
    public static void validate(String rawPassword) {
        if (rawPassword == null || rawPassword.length() < MIN_LENGTH) {
            throw new IllegalArgumentException("新密码长度不能少于 " + MIN_LENGTH + " 位");
        }
        if (rawPassword.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("新密码长度不能超过 " + MAX_LENGTH + " 位");
        }
    }
}
