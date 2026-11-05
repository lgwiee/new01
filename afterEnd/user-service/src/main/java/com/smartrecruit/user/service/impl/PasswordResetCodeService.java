package com.smartrecruit.user.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.PasswordPolicy;
import com.smartrecruit.common.utils.PasswordUtils;
import com.smartrecruit.user.entity.User;
import com.smartrecruit.user.mapper.UserMapper;
import com.smartrecruit.user.service.EmailService;
import com.smartrecruit.user.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 找回密码的「邮箱验证码」通道（T174）。
 *
 * <h3>为什么在链接通道之外还要加这一条</h3>
 * 链接通道（{@code /reset/send → /reset/verify → /reset/confirm}）有两个演示时躲不过去的短板：
 * <ol>
 *   <li><b>点链接要跳出应用</b>：手机上看邮件再回浏览器，中间很容易断掉；</li>
 *   <li><b>链接是"持有即可用"的凭据</b>：邮件被转发，任何拿到链接的人都能改密码。</li>
 * </ol>
 * 验证码通道把这两条都换掉：码在<b>当前页面</b>里输，不需要跳转；码 5 分钟过期、
 * 错 5 次就锁、成功即删 —— 转发一封邮件出去，对方也来不及（也被次数挡住）。
 *
 * <h3>整条链路的四段状态（全部在 Redis）</h3>
 * <pre>
 *   POST /reset/code          {email}
 *      → reset:code:{email}      = SHA-256(code + email)    TTL 300s   ← 只存哈希，不存明文
 *      → reset:code:try:{email}  = 0（隐式，首次错才算）      TTL 300s   ← 尝试次数
 *      → reset:code:cd:{email}   = "1"                      TTL 60s    ← 频控
 *   POST /reset/verify-code   {email, code}
 *      → 校验通过：DEL code + DEL try，发 reset:ticket:{ticket} = userId  TTL 600s
 *   POST /reset/confirm-by-code {resetTicket, password}
 *      → GETDEL 票（一次性）+ 写新密码（BCrypt）
 * </pre>
 *
 * <h3>四个"为什么这么设计"（答辩会被问）</h3>
 * <ul>
 *   <li><b>为什么存 SHA-256 而不是明文码</b>：Redis 常被 {@code redis-cli} 直接读、
 *       常进 RDB 备份。明文码等价于"任何人拿到 Redis 就能改任意账号密码"。
 *       加 email 一起哈希（而不是裸 {@code SHA-256(code)}）是为了让<b>同一个码在不同邮箱下哈希不同</b>，
 *       否则攻击者可以预计算 90 万个码的字典，一眼反查出别人的码。</li>
 *   <li><b>为什么码是 100000~999999（不留前导零）</b>：{@code "012345"} 会在前端被当数字解析成
 *       12345、被输入框 trim 掉首零、被 JSON 当数字丢掉前导零 —— 三种都表现为"码明明对却校验不过"。
 *       牺牲 10 万个码空间换掉一整类前端坑，值。</li>
 *   <li><b>为什么发码永远回同一句话</b>：邮箱存在与否属于用户隐私，回"该邮箱未注册"
 *       就等于免费提供一份"这个邮箱有没有在本站注册"的查询接口。
 *       所以不存在/格式错/被频控，对外<b>与成功一模一样</b>。</li>
 *   <li><b>为什么校验失败不区分"错"和"过期"</b>：同理。区分开等于告诉攻击者
 *       "这个邮箱确实收到过码，只是你猜错了"，把爆破目标从"任意邮箱"收窄到"确实注册过的邮箱"。</li>
 * </ul>
 *
 * <h3>与链接通道的关系</h3>
 * 两条通道<b>并存</b>，互不影响：本类不改 {@code PasswordResetService} 的任何行为，
 * 也不用 {@code password_reset_token} 表。链接通道的 token 是"库里一行"，
 * 验证码通道的票是"Redis 里一个键"—— 两者的一次性语义各自成立。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordResetCodeService {

    /** 验证码有效期（工单 §1：300 秒）。 */
    static final Duration CODE_TTL = Duration.ofSeconds(300);

    /** 换票后的有效期（工单 §2：600 秒）。票比码长，因为用户此时已经在设密码了。 */
    static final Duration TICKET_TTL = Duration.ofSeconds(600);

    /** 同邮箱重发间隔（工单 §1：60 秒）。 */
    static final Duration RESEND_COOLDOWN = Duration.ofSeconds(60);

    /** 尝试次数上限（工单 §1：5 次）。超了连比对都不做，直接判失败。 */
    static final int MAX_ATTEMPTS = 5;

    /**
     * 发码接口的固定应答文案（工单 §1：不论邮箱是否存在都用这一句）。
     * public：控制器要原样回这句话，两处各写一遍迟早会漂。
     */
    public static final String MSG_SENT = "若该邮箱已注册，验证码已发送";

    /** 校验失败的固定文案（工单 §2：不区分"错"与"过期"）。 */
    static final String MSG_CODE_INVALID = "验证码错误或已过期";

    /** 票失效的固定文案（工单 §3）。 */
    static final String MSG_TICKET_INVALID = "验证链接已失效，请重新获取验证码";

    static final String KEY_CODE = "reset:code:";
    static final String KEY_TRY = "reset:code:try:";
    static final String KEY_CD = "reset:code:cd:";
    static final String KEY_TICKET = "reset:ticket:";

    /** 与链接通道共用同一条邮箱判据（见 {@link PasswordResetService#EMAIL_PATTERN}）。 */
    private static final Pattern EMAIL_PATTERN = PasswordResetService.EMAIL_PATTERN;

    private final StringRedisTemplate redis;
    private final UserMapper userMapper;
    private final UserService userService;
    private final EmailService emailService;

    /**
     * 码生成器。<b>进程级共享一个实例</b>：{@code new SecureRandom()} 每次构造都要重新播种
     * （不同 JDK 上可能读 /dev/urandom 或做一次熵估计），放在方法里等于每次发码多付一笔初始化成本。
     * SecureRandom 本身线程安全。
     */
    private static final SecureRandom CODE_RANDOM = new SecureRandom();

    /**
     * 发码（工单 §1）。
     *
     * <p><b>顺序是这一单的核心</b>，改任何一步都会破掉一条验收：
     * <pre>
     *   空/格式错            → 直接返回，<b>一次 Redis、一次库都不碰</b>
     *   60 秒内来过          → 直接返回（不发信、不覆盖旧码）
     *   查用户：查不到/无密码 → 直接返回（不发信、不写码）
     *   占位 60 秒（SETNX）   → 抢不到说明并发的另一发已经在发了
     *   写码 + 清零计数       → 先写码再发信：发信失败要能"删掉刚写的码"
     *   发信  ← 失败在这里抛 503，并回滚上面写的码/计数/占位
     * </pre>
     *
     * <p><b>为什么"邮箱不存在"什么都不写</b>：写 {@code cd} 也是写，而"Redis 里有没有这个邮箱的痕迹"
     * 本身就是一条可被推断的信息（验收 §4 明确要求"不存在邮箱 → Redis 不写码"）。
     * 宁可少一层"假频控"，也不留痕迹。
     *
     * <p><b>为什么要连发信失败的占位一起删</b>：不删的话，运维把授权码改回来的那 60 秒里，
     * 用户照着"请稍后重试"重试会被自己的上一次失败挡住 —— 提示让他重试，重试却毫无反应。
     * 这条与 T173 链接通道的处理保持一致（{@code PasswordResetService#sendResetLink}）。
     */
    public void sendCode(String email) {
        String trimmed = email == null ? null : email.trim();

        // ── ① 空 / 格式错：不查库、不写 Redis、不发信 ─────────────────────────────
        if (trimmed == null || trimmed.isEmpty() || !EMAIL_PATTERN.matcher(trimmed).matches()) {
            log.info("验证码请求的邮箱为空或格式不合法，按成功处理且不查库（防枚举）");
            return;
        }

        // 键与哈希输入统一小写：邮箱大小写不敏感，若键用小写、哈希用原串，
        // "A@x.com" 存的码用 "a@x.com" 校验就会永远对不上。
        String key = trimmed.toLowerCase(Locale.ROOT);
        ValueOperations<String, String> ops = redis.opsForValue();

        // ── ② 60 秒频控：命中就"假装又发了一次" ──────────────────────────────────
        if (ops.get(KEY_CD + key) != null) {
            log.info("验证码请求过于频繁（60 秒内重复），本次不再发信：{}", key);
            return;
        }

        // ── ③ 查用户：查不到 / 三方登录账号（无本地密码）→ 什么都不做 ─────────────
        User user = userService.findByEmail(trimmed);
        if (user == null || user.getPassword() == null) {
            log.info("验证码请求：邮箱未注册或无本地密码，按成功处理：{}", key);
            return;
        }

        // ── ④ 占位（SETNX）：两个并发请求只有一个能走到发信 ─────────────────────
        // 用 Redis 而不是 T173 链接通道那个内存 Map：验证码的频控必须<b>跨实例</b>生效，
        // 否则两台机器各发一封，"60 秒只收一封"就不成立（链接通道可接受这个偏差，
        // 因为重复链接无害；验证码重复发送会直接让人以为被刷）。
        if (!Boolean.TRUE.equals(ops.setIfAbsent(KEY_CD + key, "1", RESEND_COOLDOWN))) {
            log.info("验证码请求并发重复（占位失败），本次不再发信：{}", key);
            return;
        }

        String code = generateCode();
        String codeHash = sha256(code + key);
        try {
            // ── ⑤ 先写码，再发信 ────────────────────────────────────────────────
            // 顺序不能反：反了就变成"信已发出、码还没写"，用户拿到一个查不到的码，
            // 而且发信失败时也没有"刚写的码"可以回滚。
            ops.set(KEY_CODE + key, codeHash, CODE_TTL);
            redis.delete(KEY_TRY + key);   // 新码重新给 5 次机会
            emailService.sendResetCodeEmail(trimmed, code);
        } catch (RuntimeException e) {
            // ── ⑥ 回滚：码、计数、频控占位全部删掉 ─────────────────────────────
            // 留一个"用户永远不知道的码"比不发更糟：它会让用户在下一次请求里
            // 拿新码去撞旧哈希（哈希是按码算的，撞不上），却看不出任何原因。
            redis.delete(KEY_CODE + key);
            redis.delete(KEY_TRY + key);
            redis.delete(KEY_CD + key);
            log.warn("验证码发送失败，已回滚 Redis 里的码与占位：{}", key);
            throw e;   // 原样抛：EmailService 抛的是 BusinessException(503)
        }

        // 日志里只留"码的指纹"，不留码本身（工单约束：日志不许打印明文验证码）。
        // 指纹 = 哈希前 8 位：够和 Redis 里的值对账、够判"两次请求是不是同一个码"，
        // 但 16^8 的空间无法逆推出 6 位码。
        log.info("验证码已发送：{}，codeHash={}..，TTL={}s", key,
                codeHash.substring(0, 8), CODE_TTL.toSeconds());
    }

    /**
     * 校验验证码并换一次性票（工单 §2）。
     *
     * <p><b>校验顺序固定为</b>：码存在 → 未超 5 次 → 哈希比对。
     * 先判次数再比对，是为了让"第 6 次"根本不进入比对（验收 §2 明确要这个行为）——
     * 否则超限后每次仍做一次 SHA-256，等于白送一次猜测机会。
     *
     * <p><b>成功即 DEL 码与计数</b>：码是"看一眼就作废"的凭据。若保留，
     * 用户手滑刷新页面再填一次同一个码还能换第二张票，等于把一次性摊成两次。
     *
     * <p><b>为什么成功时还要再查一次用户</b>：发码到验码之间可能过去了 5 分钟，
     * 这期间账号可能被删、密码被别的通道改过（三方登录账号没有本地密码）。
     * 不查就会签出一张"指向不存在用户"的票，等用户设完密码才在 UPDATE 里影响 0 行 ——
     * 那种"提示成功、实际什么都没改"是最难查的一类故障。
     *
     * @return 32 位一次性票
     */
    public String verifyCode(String email, String code) {
        String trimmed = email == null ? null : email.trim();
        if (trimmed == null || trimmed.isEmpty() || !EMAIL_PATTERN.matcher(trimmed).matches()) {
            // 格式错也回"码错误或已过期"：这里若回"邮箱格式不对"，就把
            // "这个字符串被当成邮箱解析过"这一位信息白送出去（与发码侧同一套理由）。
            throw badCode();
        }

        String key = trimmed.toLowerCase(Locale.ROOT);
        ValueOperations<String, String> ops = redis.opsForValue();

        String storedHash = ops.get(KEY_CODE + key);
        // ① 码不存在（从未发过 / 已过期 / 已被用过）——三个原因合并成一句话
        if (storedHash == null) {
            throw badCode();
        }

        // ② 次数上限：超了直接失败，<b>不再比对</b>
        long attempts = readAttempts(ops.get(KEY_TRY + key));
        if (attempts >= MAX_ATTEMPTS) {
            log.warn("验证码尝试次数已达上限（{} 次），直接拒绝：{}", MAX_ATTEMPTS, key);
            throw badCode();
        }

        // ③ 哈希比对。用 MessageDigest.isEqual（定长比较）而不是 String.equals：
        // equals 在首个不同字节就返回，理论上能用响应时间差逐位猜（本项目量级下是理论问题，
        // 但换成 isEqual 是一行的事，没有理由留个已知弱点）。
        String input = code == null ? "" : code.trim();
        if (!MessageDigest.isEqual(
                storedHash.getBytes(StandardCharsets.UTF_8),
                sha256(input + key).getBytes(StandardCharsets.UTF_8))) {
            long now = ops.increment(KEY_TRY + key);
            if (now == 1L) {
                // 计数与码同寿命：码过期了计数也该消失，否则下次发码会接着用旧计数
                // （虽然发码时会 DEL，但显式给 TTL 才不依赖调用顺序）。
                redis.expire(KEY_TRY + key, CODE_TTL);
            }
            log.warn("验证码不匹配：{}，已失败 {} / {} 次", key, now, MAX_ATTEMPTS);
            throw badCode();
        }

        // ④ 通过：再确认一次账号还可用，然后签票
        User user = userService.findByEmail(trimmed);
        if (user == null || user.getPassword() == null) {
            log.warn("验证码校验通过但账号已不可用（不存在或改为三方登录）：{}", key);
            throw badCode();
        }

        String ticket = UUID.randomUUID().toString().replace("-", "");   // 32 位
        ops.set(KEY_TICKET + ticket, String.valueOf(user.getId()), TICKET_TTL);

        // ⑤ 一次性：码与计数立刻作废（放在签票之后，保证"票已发出去"才消费码）
        redis.delete(KEY_CODE + key);
        redis.delete(KEY_TRY + key);

        log.info("验证码校验通过，已签发票：userId={}，票 TTL={}s", user.getId(), TICKET_TTL.toSeconds());
        return ticket;
    }

    /**
     * 用票改密码（工单 §3）。
     *
     * <p><b>为什么先校验密码强度、再消费票</b>：顺序反过来的话，用户输了个 5 位密码
     * 就被扣掉一张票，得重新收一次验证码才能再试 —— 明明只是打字少了一位。
     * 密码不合法时票<b>原样保留</b>，用户改一下长度就能继续。
     *
     * <p><b>为什么用 {@code getAndDelete} 而不是 {@code get} + {@code delete}</b>：
     * 后者在并发下会让两个请求都读到票、都去改密码（后一个覆盖前一个）。
     * {@code GETDEL} 是 Redis 6.2 的原子命令，"读到"和"作废"在同一跳里完成，
     * 天然保证"一张票只改一次"。
     *
     * <p><b>票里只放 userId</b>，不放邮箱：票是 32 位随机串（122 bit 熵），
     * 但少放一个 PII 就少一处泄露面 —— 反正票的用途只有"哪个人要改密码"。
     */
    public void resetPasswordByTicket(String resetTicket, String password) {
        if (resetTicket == null || resetTicket.isBlank()) {
            throw ticketInvalid();
        }

        ValueOperations<String, String> ops = redis.opsForValue();
        // 先 GET 一次只为"不存在就快速失败"，真正决定成败的是下面的 GETDEL。
        if (ops.get(KEY_TICKET + resetTicket) == null) {
            throw ticketInvalid();
        }

        // 密码口径与个人中心"修改密码"完全同源（common 里的 PasswordPolicy），不另写一套。
        PasswordPolicy.validate(password);

        String userIdText = ops.getAndDelete(KEY_TICKET + resetTicket);
        if (userIdText == null) {
            // 并发/重复提交：另一次请求已经把票取走了
            log.warn("验证码票已被使用（并发或重复提交）");
            throw ticketInvalid();
        }

        long userId = Long.parseLong(userIdText);
        LambdaUpdateWrapper<User> update = new LambdaUpdateWrapper<>();
        update.eq(User::getId, userId)
                // 必须走 BCrypt，绝不明文入库（与 changePassword 同一个写法）
                .set(User::getPassword, PasswordUtils.encode(password))
                .set(User::getUpdatedAt, LocalDateTime.now());
        int rows = userMapper.update(null, update);
        if (rows == 0) {
            // 票有、人没了。票已作废，如实报"失效"——不要假装成功。
            log.warn("验证码票有效但用户不存在：userId={}，UPDATE 影响 0 行", userId);
            throw ticketInvalid();
        }

        // 日志只记 userId：密码（哪怕哈希）不进日志。
        log.info("通过验证码重置密码成功：userId={}", userId);
    }

    // ── 内部工具 ────────────────────────────────────────────────────────────────

    /** 6 位、100000~999999：首位不为 0，避免前端把码当数字解析时丢掉前导零。 */
    private String generateCode() {
        // SecureRandom 而不是 Random：码是可换密码的凭据，用可预测的伪随机序列
        // 等于把 90 万种可能缩成"猜种子"。
        return String.valueOf(100000 + CODE_RANDOM.nextInt(900000));
    }

    private static long readAttempts(String raw) {
        if (raw == null) {
            return 0L;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            // 值被人手改坏就当"已用尽"：宁可让用户重新收码，也不放开次数限制。
            return MAX_ATTEMPTS;
        }
    }

    /** SHA-256 十六进制（64 位小写）。Redis 里存的就是这个，不是 6 位明文。 */
    static String sha256(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 必须支持的算法，走到这里说明 JDK 被裁剪过 —— 属于环境故障。
            throw new IllegalStateException("当前 JRE 不支持 SHA-256", e);
        }
    }

    /** 400 + 统一文案。用 {@code BusinessException(BAD_REQUEST, 文案)}：code 400 → HTTP 400。 */
    private static BusinessException badCode() {
        return new BusinessException(ResultCode.BAD_REQUEST, MSG_CODE_INVALID);
    }

    private static BusinessException ticketInvalid() {
        return new BusinessException(ResultCode.BAD_REQUEST, MSG_TICKET_INVALID);
    }
}
