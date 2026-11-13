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
 * <h3>T203：为什么两条路径都要"拉到一个共同下限"</h3>
 * 上面那条"查不到就返回成功"只解决了<b>文案</b>不泄露邮箱是否存在，<b>耗时</b>照样泄露：
 * 存在账号要真发一封信（实测 2176ms / 1408ms 两次），不存在直接 return（11~76ms）——
 * 同一个接口差 28~128 倍，攻击者拿 {@code curl -w %{time_total}} 就能枚举出"这个邮箱注册过没有"。
 * <p>改法：<b>存在与不存在两条出口都调用 {@link #alignResponseTime}</b>，
 * 让每次请求的响应时间都不早于 {@code password.reset.response-floor-ms}（默认 2500ms）。
 * <ul>
 *   <li><b>为什么不只给"不存在"分支加延时</b>：那样 SMTP 变快时差值会反向放大
 *       ——发信 500ms + 不存在 2500ms = 5 倍。两条都按同一下限走，
 *       差值只剩 {@code max(0, 发信耗时 - 下限)}，发信在 1~2.2s 区间时差值为 0。</li>
 *   <li><b>为什么不用异步发信</b>：{@code EmailService} 的类注释写得很清楚——
 *       T173 特意把 {@code @Async} 去掉，就是为了"发信失败能顺着调用栈变成 503"。
 *       改回异步等于把"接口 200、邮件一封没到"那个 bug 原样请回来
 *       （T173 记的原话：真要异步，得配 {@code send_status} 让前端能查，那是另一单）。
 *       本单不碰那条口径，只补耗时。</li>
 *   <li><b>代价（如实记）</b>：每个格式合法的请求至少占用请求线程 2.5 秒，
 *       改前"不存在"只占 11ms —— 也就是说这个接口的资源开销被放大了约 200 倍。
 *       防枚举的常规代价；真要防刷，应在网关做 IP 级限流（不在本单范围）。
 *       另外发信**失败**（503）的那次不参与拉平——它本来就是错误分支，见 {@link #alignResponseTime}。</li>
 *   <li><b>不影响 60 秒频控</b>：频控判断在 ② 就 return 了，比拉平更早，
 *       所以 60 秒内的重复请求仍是几十毫秒返回（验收时正是用它证明频控没被拖慢）。</li>
 * </ul>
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

    /**
     * 响应时间下限（毫秒），T203。{@code <= 0} 表示关闭拉平（单测里用）。
     *
     * <p>取值 2500 的依据：本机实测发信耗时 1408ms / 2176ms，SMTP 三个超时都是 5s。
     * 取 2500 后，只要发信不超过 2500ms，两条路径的响应时间就都是 2500ms（差值 0）；
     * 发信超过 2500ms 才产生差值（2.5s→5s 时比值 < 2，仍在工单判据内）。
     * 之所以做成配置项而不是写死常量：换台机器/SMTP 变快变慢时能在 yaml 里调，
     * 不用重新编译——但**默认值就是正式口径**，yaml 里不配也生效。
     */
    @Value("${password.reset.response-floor-ms:2500}")
    private long responseFloorMs = 2500L;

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
        // T203：计时的起点。必须在任何分支之前取 —— 拉平算的是"这个请求总共花了多久"。
        long startedAt = System.currentTimeMillis();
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
            // T203：这条出口改前 11~76ms 就返回了，与发信那条差 28~128 倍。
            // 拉到同一下限，调用方无法再用耗时判断邮箱是否存在。
            alignResponseTime(startedAt);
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
        // T203：发信那条出口也要拉平（见类注释：只补一边会在 SMTP 变快时反向放大差值）。
        alignResponseTime(startedAt);
        log.info("重置密码 token 已入库：userId={}，已发送至 {}", user.getId(), key);
    }

    /**
     * 把本次请求的响应时间拉到 {@link #responseFloorMs} 以上（T203 防枚举）。
     *
     * <p><b>为什么是"下限"而不是"给不存在分支睡固定 2 秒"</b>：只给一边加延时时，
     * 差值等于两边耗时之差的绝对值 —— SMTP 快的时候会从"慢=存在"翻转成"慢=不存在"，
     * 侧信道并没有被消掉，只是换了个方向。两条出口共用同一个下限，
     * 差值就变成 {@code max(0, 发信耗时 - 下限)}，只剩"SMTP 比下限还慢"这一种情况。
     *
     * <p><b>不参与拉平的两条出口</b>（都是刻意留的）：
     * <ul>
     *   <li><b>空/格式错</b>：调用方本来就知道自己发了个什么，不涉及"邮箱是否存在"；</li>
     *   <li><b>60 秒频控命中</b>：命中的前提是"刚刚请求过同一个邮箱"，同样不泄露存在性，
     *       而且这里必须快 —— 被刷时每个请求都睡 2.5 秒，等于自伤。</li>
     * </ul>
     * <b>发信失败（503）也不拉平</b>：那是错误分支，SMTP 挂掉时"存在=503 / 不存在=200"
     * 确实是残留的一处可探测信号，但要修它得先把发信失败改成不报错（T173 明确反对），
     * 本单不动。如实记在这里，不假装已经全平。
     *
     * <p><b>被打断时怎么办</b>：恢复中断标记后直接返回，**不重试、不报错** ——
     * 客户端已经断开时，这里多睡一会儿没有任何意义。
     */
    private void alignResponseTime(long startedAt) {
        if (responseFloorMs <= 0) {
            return;
        }
        long remaining = responseFloorMs - (System.currentTimeMillis() - startedAt);
        if (remaining <= 0) {
            return;
        }
        try {
            Thread.sleep(remaining);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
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
