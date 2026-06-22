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
import java.util.UUID;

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
     * 发送重置链接
     */
    public void sendResetLink(String email) {
        User user = userService.findByEmail(email);
        if (user == null || user.getPassword() == null) {
            return;
        }

        String token = UUID.randomUUID().toString().replace("-", "");
        PasswordResetToken resetToken = new PasswordResetToken();
        resetToken.setUserId(user.getId());
        resetToken.setToken(token);
        resetToken.setExpiresAt(LocalDateTime.now().plusHours(1));
        resetToken.setUsed(0);
        resetToken.setCreatedAt(LocalDateTime.now());

        tokenMapper.insert(resetToken);

        String resetUrl = frontendUrl + "/reset-password?token=" + token;
        emailService.sendResetEmail(email, resetUrl);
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
