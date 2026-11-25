package com.smartrecruit.user.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.common.utils.PasswordPolicy;
import com.smartrecruit.common.utils.PasswordUtils;
import com.smartrecruit.user.dto.LoginRequest;
import com.smartrecruit.user.dto.OauthStatusResponse;
import com.smartrecruit.user.dto.RegisterRequest;
import com.smartrecruit.user.dto.UserInfoResponse;
import com.smartrecruit.user.entity.User;
import com.smartrecruit.user.exception.EmailAlreadyExistsException;
import com.smartrecruit.user.exception.RegisterRateLimitedException;
import com.smartrecruit.user.mapper.UserMapper;
import com.smartrecruit.user.mapper.UserRelationMapper;
import com.smartrecruit.user.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    /**
     * 邮箱格式校验。
     *
     * <p>前端只做了 {@code value.includes('@')} 的粗校验，挡不住 "a@b" 这种
     * 缺顶级域、或者 "a b@c.com" 这种带空格的输入，所以后端必须再实校一遍。
     */
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    private final UserMapper userMapper;
    private final UserRelationMapper userRelationMapper;

    // ==================== 注册频控（T79/F6） ====================

    /**
     * 频控窗口：10 分钟。与 T78 投稿频控取同一个量级，答辩时口径好对照。
     */
    private static final long REGISTER_WINDOW_MS = 10 * 60 * 1000L;

    /**
     * 单个 IP 在一个窗口内允许的注册次数。
     *
     * <p>为什么是 3：正常情况下一个 IP（家里 / 宿舍 / 公司共用的出口地址）
     * <b>不会</b>在 10 分钟里注册 3 个以上账号。
     * 而 T78 那套"每用户 10 分钟 3 条投稿"的频控，它的绕法恰恰就是
     * <b>注册一批小号轮流投稿</b> —— 把注册这一步卡住，那个绕法当场失效。
     * 本单也因此比"AJAX 随便加个防抖"重要：防抖防的是误触，这里防的是<b>刻意的多账号</b>。
     */
    private static final int REGISTER_MAX_IN_WINDOW = 3;

    /**
     * IP -&gt; 该 IP 最近若干次注册的时间戳。
     *
     * <p><b>内存计数，与 T78 投稿频控同一套思路</b>：本项目是单机演示部署，
     * 为了它引入 Redis 做分布式计数会多一个中间件（违反 T79"不引依赖"）。
     * 代价写在这里（也要写进报告）：① 服务重启计数清零；② 多实例部署时按实例各自计数。
     * 这两条都不影响"挡住脚本批量注册"这个目的 —— 攻击者拿不到更多实例。
     */
    private final Map<String, Deque<Long>> recentRegisters = new ConcurrentHashMap<>();

    @Override
    public String login(LoginRequest request) {
        User user = findByEmail(request.getEmail());
        if (user == null) {
            throw new BusinessException(ResultCode.USER_NOT_FOUND);
        }

        if (!PasswordUtils.matches(request.getPassword(), user.getPassword())) {
            // ── T171：密码错误从"裸 RuntimeException（码 500）"改成带码抛出 ──────────
            // 改前：这条业务失败被 GlobalExceptionHandler 兜成 code=500 / HTTP 500，
            // 监控里"用户把密码打错"和"服务挂了"是同一条告警。现在 code 仍是 602（不变），
            // HTTP 由 ResultStatusAdvice 按表翻成 401（认证失败）。
            // ⚠️ 文案由 ResultCode.PASSWORD_ERROR 提供，与改前逐字一致（"密码错误"）。
            throw new BusinessException(ResultCode.PASSWORD_ERROR);
        }

        // ── T222 ①：密码通过之后再判"能不能用" ────────────────────────────────────
        // 改前：验完密码直接签发 JWT，**没看 status** —— 管理端把人拉黑之后，
        // 只要对方还知道密码（或者手里还有一次没发出去的登录请求），照样拿到新令牌。
        // "禁用"于是只改了数据库，没有改变任何鉴权结果。
        //
        // ① 为什么放在密码校验**之后**：放前面的话，任何人只要知道邮箱，
        //    不需要密码就能通过"返回的是密码错误还是已禁用"探出这个账号存在且被封。
        //    先验密码，等于要求调用方已经证明了身份，再说"你的账号不能用"。
        // ② 为什么是 403（ResultCode.USER_DISABLED → ResultStatusAdvice 表里 606→403）：
        //    "身份是真的、但不允许做这件事"正是 403 的语义；401 会让人以为是登录态过期。
        // ③ 文案只说"账号已被禁用，请联系管理员"，不点名 status 字段、不说封禁原因（见 ResultCode）。
        if (isDisabled(user)) {
            log.warn("禁用账号尝试登录被拒：userId={}", user.getId());
            throw new BusinessException(ResultCode.USER_DISABLED);
        }

        return JwtUtils.generateToken(user.getId(), user.getUsername(), user.getRole().toString());
    }

    /**
     * 「这个账号被禁用了吗」（T222 ①）。
     *
     * <p>{@code sys_user.status}：{@code 0} = 禁用/冻结，{@code 1} = 正常（见
     * {@code updateStatus} 的入参校验）。<b>null 按"正常"处理</b> —— 历史数据里
     * 可能有不带 status 的老行，把它当禁用会平白锁死一批人；而新建用户
     * （{@code register}）一律写 1，所以这条路只在脏数据上才会走到。
     */
    private static boolean isDisabled(User user) {
        return user.getStatus() != null && user.getStatus() == 0;
    }

    @Override
    public String register(RegisterRequest request, String clientIp) {
        User existingUser = findByEmail(request.getEmail());
        if (existingUser != null) {
            // T80/P1-a：改前这里是裸 RuntimeException，被 common 的全局处理器兜成
            // Result.error(message) → code 固定 500，等于把"邮箱已被注册"谎报成服务器错误。
            // 换成专用类型后由 Controller 精确翻成 605。⚠️ 不要改回 RuntimeException。
            throw new EmailAlreadyExistsException(ResultCode.EMAIL_ALREADY_EXISTS.getMessage());
        }

        // 频控刻意放在"邮箱是否已被注册"**之后** —— 与 T78 投稿同源取舍：
        // 用户手抖重复提交同一个邮箱，不该消耗他自己的注册配额。
        // 这个顺序不会削弱防护：绕频控必须"每次换一个新邮箱"，那种请求照样计数。
        checkRegisterRateLimit(clientIp);

        User user = new User();
        user.setUsername(generateUsername());
        user.setPassword(PasswordUtils.encode(request.getPassword()));
        user.setEmail(request.getEmail());
        user.setRole(0);
        user.setStatus(1);
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());

        userMapper.insert(user);

        return JwtUtils.generateToken(user.getId(), user.getUsername(), user.getRole().toString());
    }

    /**
     * 检查并记录一次注册；超限抛 {@link RegisterRateLimitedException}。
     *
     * <p>检查与记录在同一把锁里完成，避免"两个并发请求同时挤过检查"。
     * 与 T78 投稿频控一样，计的是<b>发起次数</b>而不是成功次数。
     *
     * <p><b>为什么按 IP 而不是按账号</b>：注册的目的就是"造新账号"，
     * 按账号计数等于没加（每个账号天然只注册一次）。只有按 IP 才能挡住
     * 「同一个出口地址批量开小号」这件事。
     */
    private void checkRegisterRateLimit(String clientIp) {
        String key = (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.trim();
        Deque<Long> stamps = recentRegisters.computeIfAbsent(key, k -> new ArrayDeque<>());
        long now = System.currentTimeMillis();
        synchronized (stamps) {
            while (!stamps.isEmpty() && now - stamps.peekFirst() > REGISTER_WINDOW_MS) {
                stamps.pollFirst();
            }
            if (stamps.size() >= REGISTER_MAX_IN_WINDOW) {
                long waitMs = REGISTER_WINDOW_MS - (now - stamps.peekFirst());
                long waitMin = Math.max(1, (waitMs + 59_999) / 60_000);
                throw new RegisterRateLimitedException("注册过于频繁：同一 IP 每 "
                        + (REGISTER_WINDOW_MS / 60_000) + " 分钟最多注册 "
                        + REGISTER_MAX_IN_WINDOW + " 个账号，请 " + waitMin + " 分钟后再试");
            }
            stamps.addLast(now);
        }
        // 顺手清理"整条队列都已过期"的条目，避免长期运行后 map 堆着不再注册的 IP。
        recentRegisters.entrySet().removeIf(e -> {
            Deque<Long> d = e.getValue();
            synchronized (d) {
                return d.isEmpty() || now - d.peekLast() > REGISTER_WINDOW_MS;
            }
        });
    }

    @Override
    public UserInfoResponse getUserInfo(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ResultCode.USER_NOT_FOUND);
        }
        return toResponse(user);
    }

    @Override
    public User findByEmail(String email) {
        return userMapper.selectByEmail(email);
    }

    private String generateUsername() {
        return "user_" + UUID.randomUUID().toString().substring(0, 8);
    }

    @Override
    public List<UserInfoResponse> listAllUsers() {
        // 显式按 id 排序：不写 ORDER BY 时 MySQL 的返回顺序不保证，
        // 管理端列表会随索引变化而"莫名其妙换序"。
        return userMapper.selectList(
                        Wrappers.<User>lambdaQuery().orderByAsc(User::getId))
                .stream()
                .map(this::toResponse)
                .toList();
    }

    /**
     * 实体转响应。集中在这里，避免 getUserInfo 和 listAllUsers 各写一份——
     * 之前就是因为写了两份，两边一起漏掉了 status 和 createdAt。
     */
    private UserInfoResponse toResponse(User user) {
        UserInfoResponse response = new UserInfoResponse();
        response.setId(user.getId());
        response.setUsername(user.getUsername());
        response.setEmail(user.getEmail());
        response.setRole(user.getRole());
        response.setAvatarUrl(user.getAvatarUrl());
        response.setStatus(user.getStatus());
        response.setCreatedAt(user.getCreatedAt());
        return response;
    }

    @Override
    public void updateStatus(Long userId, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new IllegalArgumentException("用户状态只能是 0（禁用）或 1（正常）");
        }
        if (userMapper.selectById(userId) == null) {
            throw new BusinessException(ResultCode.USER_NOT_FOUND);
        }

        User update = new User();
        update.setId(userId);
        update.setStatus(status);
        update.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(update);

        // ── T222 ①：这一行之后，改动**立刻**对已签发的令牌生效 ──────────────────────
        // 为什么不需要"主动失效缓存/版本号"：吊销检查（common 的 JdbcUserStatusChecker）
        // 刻意不做任何缓存，每个已登录请求直查本行 status。所以"失效动作"就是上面这条
        // UPDATE 本身 —— 下一个请求读到 0，LoginRequiredAuthFilter / AdminOnlyAuthFilter
        // 立刻回 401；解封写回 1，下一个请求就能进，登录接口也能立刻签发新令牌。
        // ⚠️ 若将来给 JdbcUserStatusChecker 加缓存（Redis / 进程内），
        //    **必须**在这里补一次 evict，否则本行注释与实现就不一致了。
        log.info("用户状态已更新：userId={}, status={}（吊销检查无缓存，已即时生效）", userId, status);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteUser(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ResultCode.USER_NOT_FOUND);
        }
        if (user.getRole() != null && user.getRole() == 1) {
            throw new RuntimeException("管理员账号不允许删除");
        }

        // 先点清关联数据再决定是否放行。直接删的话，外键 RESTRICT 会抛
        // DataIntegrityViolationException，前端只能看到一句没有信息量的
        // "删除失败"，排不出是简历挡着还是第三方绑定挡着。
        int resumes = userRelationMapper.countResumes(userId);
        int matches = userRelationMapper.countMatchRecords(userId);
        int oauth = userRelationMapper.countOauthBindings(userId);

        if (resumes > 0 || matches > 0 || oauth > 0) {
            throw new RuntimeException(String.format(
                    "该用户还有关联数据（简历 %d 份、匹配记录 %d 条、第三方绑定 %d 个），请先清理后再删除",
                    resumes, matches, oauth));
        }

        userMapper.deleteById(userId);
        log.info("用户已删除：userId={}, username={}", userId, user.getUsername());
    }

    // ==================== 个人中心 ====================
    // Profile.vue 调了 5 个后端此前不存在的接口，这里补齐。

    @Override
    public OauthStatusResponse getOauthStatus(Long userId) {
        User user = requireUser(userId);

        // 真去数 user_oauth 里的绑定记录，而不是无脑返回 false。
        // Gitee 入口虽然已下线，但历史绑定数据还在表里；无脑返回 false
        // 会让"已绑定且没有本地密码"的账号重新暴露出密码设置入口。
        boolean giteeBound = userRelationMapper.countOauthBindings(userId) > 0;

        boolean hasLocalPassword = user.getPassword() != null && !user.getPassword().isBlank();
        // 必须同时满足"绑过第三方"和"没有本地密码"才算第三方账号。
        // 只要设过密码，就不该隐藏账号安全设置——否则用户再也改不了自己的密码。
        boolean isOauthUser = giteeBound && !hasLocalPassword;

        OauthStatusResponse response = new OauthStatusResponse();
        response.setGiteeBound(giteeBound);
        response.setIsOauthUser(isOauthUser);
        return response;
    }

    @Override
    public UserInfoResponse updateEmail(Long userId, String email) {
        String value = email == null ? "" : email.trim();

        if (value.isEmpty()) {
            throw new IllegalArgumentException("邮箱不能为空");
        }
        // sys_user.email 是 varchar(50)，超长会被 MySQL 严格模式直接拒掉，
        // 在这里先给出可读的提示。
        if (value.length() > 50) {
            throw new IllegalArgumentException("邮箱长度不能超过 50 个字符");
        }
        if (!EMAIL_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("邮箱格式不正确");
        }

        User user = requireUser(userId);

        // 先查一次唯一性：sys_user.email 上有唯一索引，直接 update 撞库会抛
        // DataIntegrityViolationException，前端只能看到笼统的"系统异常"。
        User other = userMapper.selectByEmail(value);
        if (other != null && !other.getId().equals(userId)) {
            // T171：605 由裸 RuntimeException 换成带码抛出 → HTTP 409（冲突）。
            // 与注册那条 605 的文案同源（EMAIL_ALREADY_EXISTS："邮箱已被注册"）。
            throw new BusinessException(ResultCode.EMAIL_ALREADY_EXISTS);
        }
        if (value.equalsIgnoreCase(user.getEmail())) {
            // 没实际变化，省一次 UPDATE
            return toResponse(user);
        }

        User update = new User();
        update.setId(userId);
        update.setEmail(value);
        update.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(update);

        log.info("用户邮箱已更新：userId={}", userId);
        return toResponse(userMapper.selectById(userId));
    }

    @Override
    public UserInfoResponse updateUsername(Long userId, String username) {
        String value = username == null ? "" : username.trim();

        if (value.isEmpty()) {
            throw new IllegalArgumentException("用户名不能为空");
        }
        // sys_user.username 是 varchar(20) 且有唯一索引 uk_username
        if (value.length() < 2 || value.length() > 20) {
            throw new IllegalArgumentException("用户名长度需在 2-20 个字符之间");
        }

        User user = requireUser(userId);

        if (value.equals(user.getUsername())) {
            return toResponse(user);
        }

        Long taken = userMapper.selectCount(Wrappers.<User>lambdaQuery()
                .eq(User::getUsername, value)
                .ne(User::getId, userId));
        if (taken != null && taken > 0) {
            // T171：601（用户已存在）→ HTTP 409。文案"该用户名已被占用"是改前原句，
            // **一个字都没改** —— 只换码，不动用户看到的话。
            throw new BusinessException(ResultCode.USER_ALREADY_EXISTS, "该用户名已被占用");
        }

        User update = new User();
        update.setId(userId);
        update.setUsername(value);
        update.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(update);

        log.info("用户名已更新：userId={}", userId);
        return toResponse(userMapper.selectById(userId));
    }

    @Override
    public boolean verifyPassword(Long userId, String rawPassword) {
        User user = requireUser(userId);

        if (rawPassword == null || rawPassword.isEmpty()) {
            return false;
        }
        // 纯第三方账号没有本地密码，任何输入都不该通过校验
        if (user.getPassword() == null || user.getPassword().isBlank()) {
            return false;
        }
        return PasswordUtils.matches(rawPassword, user.getPassword());
    }

    @Override
    public void changePassword(Long userId, String oldPassword, String newPassword) {
        User user = requireUser(userId);

        if (user.getPassword() == null || user.getPassword().isBlank()) {
            throw new RuntimeException("当前账号未设置本地密码，无法修改");
        }
        // 旧密码错误和"用户不存在"要区分开：前者是 602，后者是 600，
        // 混在一起会让用户以为账号没了。
        // T171：602 现在还会让 HTTP 变成 401（认证失败）。个人中心的"改密码"因此也回 401 ——
        // 这是正确的语义（旧密码没通过校验就是认证失败），但前端拦截器对 401 有"清 token + 回登录页"
        // 的副作用，所以 request.js 里补了一句"带 6xx 业务码的 401 不当成会话过期"，见该文件注释。
        if (oldPassword == null || !PasswordUtils.matches(oldPassword, user.getPassword())) {
            throw new BusinessException(ResultCode.PASSWORD_ERROR);
        }
        // T174：6~64 位这条口径抽进 PasswordPolicy —— 验证码改密码那条路要用<b>同一段判断</b>，
        // 不能各写一份。文案与抛出的异常类型都没变（IllegalArgumentException → 400）。
        PasswordPolicy.validate(newPassword);
        if (PasswordUtils.matches(newPassword, user.getPassword())) {
            throw new IllegalArgumentException("新密码不能与当前密码相同");
        }

        User update = new User();
        update.setId(userId);
        // 必须走 BCrypt，绝不明文入库
        update.setPassword(PasswordUtils.encode(newPassword));
        update.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(update);

        log.info("用户密码已修改：userId={}", userId);
    }

    /** 取用户，不存在直接抛业务异常。个人中心的几个接口都要先过这一关。 */
    private User requireUser(Long userId) {
        if (userId == null) {
            throw new RuntimeException(ResultCode.UNAUTHORIZED.getMessage());
        }
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ResultCode.USER_NOT_FOUND);
        }
        return user;
    }
}
