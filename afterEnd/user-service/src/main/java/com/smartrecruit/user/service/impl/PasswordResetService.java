package com.smartrecruit.user.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.smartrecruit.common.utils.PasswordUtils;
import com.smartrecruit.user.entity.PasswordResetToken;
import com.smartrecruit.user.entity.User;
import com.smartrecruit.user.mapper.PasswordResetTokenMapper;
import com.smartrecruit.user.mapper.UserMapper;
import com.smartrecruit.user.service.EmailService;
import com.smartrecruit.user.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 找回密码（T173 改造）。
 *
 * <h3>改前的两处硬伤</h3>
 * <ol>
 *   <li><b>先 INSERT token 再发信</b>：发信失败时库里留下一条永远不会被用到的 token。
 *       2026-11-04 当天实测就躺了一条 —— 接口回 200、token 入库、邮件一封没到。</li>
 *   <li><b>不校验邮箱直接查库</b>：空邮箱 / 格式错的邮箱会走到 {@code findByEmail(null)}，
 *       既是一次无意义查询，也让"查不到"和"格式不对"走同一条路，容易被用来试探。</li>
 * </ol>
 *
 * <h3>改后的顺序（关键）</h3>
 * <pre>
 *   邮箱为空/格式错 → 直接返回成功（<b>不查库</b>，防枚举）
 *         ↓
 *   60 秒内同一邮箱来过 → 直接返回成功（<b>不发信</b>，防轰炸）
 *         ↓
 *   查用户：查不到 / 没有密码 → 返回成功（不说"没这个邮箱"，防枚举）
 *         ↓
 *   发信  ← 失败在这里抛 BusinessException(503)，<b>此时还没写库</b>
 *         ↓
 *   发信成功 → 才 INSERT token
 * </pre>
 * <b>为什么"先发信后入库"就顺带解决了 confirm 的问题</b>：{@code resetPassword}
 * 只认库里的 token，而库里的 token 现在<b>只可能是发信成功过的那一个</b>，
 * 所以不需要给表加 {@code send_status} 也不需要额外拒绝分支 —— 脏 token 从源头上不存在。
 * 这是工单方案 A 相比方案 B 少改一处的地方。
 *
 * <h3>60 秒去重为什么记在内存里</h3>
 * 项目里 Redis 依赖是引了（{@code spring-boot-starter-data-redis}）但<b>至今没有任何代码用</b>，
 * 为一条保底限流把 Redis 拉进主链路，等于给"找回密码"这个低频接口加一个必须活着的外部依赖
 * （Redis 挂了这个接口就 500）。单实例部署下 {@code ConcurrentHashMap} 足够；
 * 多实例时每个实例各自限流，<b>最坏是发两封，不会漏发</b>——这个偏差可以接受。
 * 表满时按 60 秒窗口清理（见 {@link #evictExpired}），不会无限涨。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordResetService {

    private final PasswordResetTokenMapper tokenMapper;
    private final UserMapper userMapper;
    private final UserService userService;
    private final EmailService emailService;

    @Value("${password.reset.frontend-url:http://localhost:5173}")
    private String frontendUrl;

    /** 同一邮箱的重发间隔（工单 §4：60 秒）。 */
    static final long RESEND_INTERVAL_MS = 60_000L;

    /**
     * 邮箱格式（只做"像不像一个邮箱"的粗筛，真正的可达性由发信结果决定）。
     *
     * <p>T174：包级可见，供 {@link PasswordResetCodeService} 复用 —— 验证码通道和链接通道
     * 必须用<b>同一条</b>格式判据，否则同一个字符串在两条路上一个被接受、一个被静默丢弃，
     * 用户会看到"链接能发、验证码发不出"这种没法解释的现象。
     */
    static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}$");

    /** 内存里记录"这个邮箱上次是什么时候处理过的"，键统一小写（邮箱大小写不敏感）。 */
    private final Map<String, Long> lastHandledAt = new ConcurrentHashMap<>();

    /** 上限：只用来防"被大量随机邮箱刷爆内存"，正常量级远达不到。 */
    private static final int MAX_TRACKED_EMAILS = 10_000;

    /**
     * 发送重置链接。
     *
     * <p><b>失败语义</b>：发信失败会抛 {@code BusinessException(SERVICE_UNAVAILABLE)}，
     * 由 {@code ResultStatusAdvice} 翻成 HTTP 503 + body.code=503；
     * 其余情况（邮箱不存在、格式不对、太频繁）一律返回正常 —— 对外语义是
     * "若该邮箱已注册，重置链接已发送至您的邮箱"，<b>不泄露邮箱是否存在</b>。
     */
    public void sendResetLink(String email) {
        String normalized = email == null ? null : email.trim();

        // ── ① 空 / 格式错：直接返回成功，**不查库**（工单 §4 第一条）──────────────
        // 为什么不抛"邮箱格式不正确"：那会告诉调用方"这个字符串被当成邮箱解析过"，
        // 与"邮箱是否存在"属于同一类可探测信号。前端自己已经有格式校验，这里只是保底。
        if (normalized == null || normalized.isEmpty() || !EMAIL_PATTERN.matcher(normalized).matches()) {
            log.info("找回密码请求的邮箱为空或格式不合法，按成功处理且不查库（防枚举）");
            return;
        }

        String key = normalized.toLowerCase(Locale.ROOT);

        // ── ② 60 秒内重复请求：直接返回成功，不发信（工单 §4 第二条）──────────────
        // 先"占位"再发信，而不是"发完再记时间"：否则两个并发的重复请求会同时通过检查、
        // 各发一封。compute 对同一个 key 是原子的，不同邮箱之间互不阻塞。
        long now = System.currentTimeMillis();
        boolean[] reserved = {false};
        evictExpired(now);
        lastHandledAt.compute(key, (k, last) -> {
            if (last != null && now - last < RESEND_INTERVAL_MS) {
                return last;          // 保留原时间戳 = 拒绝本次请求
            }
            reserved[0] = true;
            return now;
        });
        if (!reserved[0]) {
            log.info("找回密码请求过于频繁（60 秒内重复），本次不再发信：{}", key);
            return;
        }

        // ── ③ 查用户：查不到 / 无密码（三方登录账号）→ 返回成功，不发信 ─────────────
        User user = userService.findByEmail(normalized);
        if (user == null || user.getPassword() == null) {
            log.info("找回密码：邮箱未注册或无本地密码，按成功处理：{}", key);
            return;
        }

        // ── ④ 发信（失败在这里抛 503，此时库里还没有这条 token）───────────────────
        String token = UUID.randomUUID().toString().replace("-", "");
        String resetUrl = frontendUrl + "/reset-password?token=" + token;
        try {
            emailService.sendResetEmail(normalized, resetUrl);
        } catch (RuntimeException e) {
            // 发信失败要把"占位"撤掉：否则用户照着提示改了配置/网络后，
            // 60 秒内重试会被自己刚才那次失败挡住，反而更像"系统坏了"。
            lastHandledAt.remove(key);
            throw e;
        }

        // ── ⑤ 发信成功才入库 ────────────────────────────────────────────────────
        // 落在 ④ 之后是本单的核心一行：库里不会再有"发不出去的 token"。
        PasswordResetToken resetToken = new PasswordResetToken();
        resetToken.setUserId(user.getId());
        resetToken.setToken(token);
        resetToken.setExpiresAt(LocalDateTime.now().plusHours(1));
        resetToken.setUsed(0);
        resetToken.setCreatedAt(LocalDateTime.now());
        tokenMapper.insert(resetToken);
        log.info("重置密码 token 已入库：userId={}，已发送至 {}", user.getId(), key);
    }

    /**
     * 表快满时清掉已过 60 秒窗口的条目。
     *
     * <p>不挂定时任务：这个接口是低频的，清理放在请求路径上只多一次 size 判断。
     * 若某个 60 秒窗口内真的塞进了上万条不同邮箱（被刷），直接整体清空 ——
     * <b>宁可临时放开限流，也不让一个限流用的 Map 把内存拖下去</b>。
     */
    private void evictExpired(long now) {
        if (lastHandledAt.size() < MAX_TRACKED_EMAILS) {
            return;
        }
        lastHandledAt.entrySet().removeIf(e -> now - e.getValue() >= RESEND_INTERVAL_MS);
        if (lastHandledAt.size() >= MAX_TRACKED_EMAILS) {
            lastHandledAt.clear();
        }
    }


    /**
     * 校验 token 是否有效
     */
    public boolean verifyToken(String token) {
        PasswordResetToken resetToken = findByToken(token);
        if (resetToken == null) {
            return false;
        }
        if (resetToken.getUsed() != null && resetToken.getUsed() == 1) {
            return false;
        }
        if (resetToken.getExpiresAt().isBefore(LocalDateTime.now())) {
            return false;
        }
        return true;
    }

    /**
     * 重置密码
     */
    public void resetPassword(String token, String newPassword) {
        PasswordResetToken resetToken = findByToken(token);
        if (resetToken == null) {
            throw new RuntimeException("链接不存在");
        }
        if (resetToken.getUsed() != null && resetToken.getUsed() == 1) {
            throw new RuntimeException("链接已使用，请重新申请");
        }
        if (resetToken.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new RuntimeException("链接已过期，请重新申请");
        }

        LambdaUpdateWrapper<User> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.eq(User::getId, resetToken.getUserId())
                .set(User::getPassword, PasswordUtils.encode(newPassword))
                .set(User::getUpdatedAt, LocalDateTime.now());
        userMapper.update(null, updateWrapper);

        resetToken.setUsed(1);
        tokenMapper.updateById(resetToken);
    }

    private PasswordResetToken findByToken(String token) {
        LambdaQueryWrapper<PasswordResetToken> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PasswordResetToken::getToken, token);
        return tokenMapper.selectOne(wrapper);
    }
}
