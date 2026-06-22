package com.smartrecruit.user.service.impl;

import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.common.utils.PasswordUtils;
import com.smartrecruit.user.dto.LoginRequest;
import com.smartrecruit.user.dto.RegisterRequest;
import com.smartrecruit.user.dto.UserInfoResponse;
import com.smartrecruit.user.entity.User;
import com.smartrecruit.user.mapper.UserMapper;
import com.smartrecruit.user.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private final UserMapper userMapper;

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

        UserInfoResponse response = new UserInfoResponse();
        response.setId(user.getId());
        response.setUsername(user.getUsername());
        response.setEmail(user.getEmail());
        response.setRole(user.getRole());
        response.setAvatarUrl(user.getAvatarUrl());

        return response;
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
        List<User> users = userMapper.selectList(null);
        return users.stream().map(user -> {
            UserInfoResponse response = new UserInfoResponse();
            response.setId(user.getId());
            response.setUsername(user.getUsername());
            response.setEmail(user.getEmail());
            response.setRole(user.getRole());
            response.setAvatarUrl(user.getAvatarUrl());
            return response;
        }).toList();
    }
}
