package com.smartrecruit.user.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.common.utils.PasswordUtils;
import com.smartrecruit.user.dto.LoginRequest;
import com.smartrecruit.user.dto.OauthStatusResponse;
import com.smartrecruit.user.dto.RegisterRequest;
import com.smartrecruit.user.dto.UserInfoResponse;
import com.smartrecruit.user.entity.User;
import com.smartrecruit.user.mapper.UserMapper;
import com.smartrecruit.user.mapper.UserRelationMapper;
import com.smartrecruit.user.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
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

    @Override
    public String login(LoginRequest request) {
        User user = findByEmail(request.getEmail());
        if (user == null) {
            throw new RuntimeException(ResultCode.USER_NOT_FOUND.getMessage());
        }

        if (!PasswordUtils.matches(request.getPassword(), user.getPassword())) {
            throw new RuntimeException(ResultCode.PASSWORD_ERROR.getMessage());
        }

        return JwtUtils.generateToken(user.getId(), user.getUsername(), user.getRole().toString());
    }

    @Override
    public String register(RegisterRequest request) {
        User existingUser = findByEmail(request.getEmail());
        if (existingUser != null) {
            throw new RuntimeException(ResultCode.EMAIL_ALREADY_EXISTS.getMessage());
        }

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

    @Override
    public UserInfoResponse getUserInfo(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new RuntimeException(ResultCode.USER_NOT_FOUND.getMessage());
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
            throw new RuntimeException(ResultCode.USER_NOT_FOUND.getMessage());
        }

        User update = new User();
        update.setId(userId);
        update.setStatus(status);
        update.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(update);

        log.info("用户状态已更新：userId={}, status={}", userId, status);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteUser(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new RuntimeException(ResultCode.USER_NOT_FOUND.getMessage());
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
            throw new RuntimeException(ResultCode.EMAIL_ALREADY_EXISTS.getMessage());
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
            throw new RuntimeException("该用户名已被占用");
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
        if (oldPassword == null || !PasswordUtils.matches(oldPassword, user.getPassword())) {
            throw new RuntimeException(ResultCode.PASSWORD_ERROR.getMessage());
        }
        if (newPassword == null || newPassword.length() < 6) {
            throw new IllegalArgumentException("新密码长度不能少于 6 位");
        }
        if (newPassword.length() > 64) {
            throw new IllegalArgumentException("新密码长度不能超过 64 位");
        }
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
            throw new RuntimeException(ResultCode.USER_NOT_FOUND.getMessage());
        }
        return user;
    }
}
