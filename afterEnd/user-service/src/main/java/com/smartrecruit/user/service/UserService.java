package com.smartrecruit.user.service;

import com.smartrecruit.user.dto.LoginRequest;
import com.smartrecruit.user.dto.RegisterRequest;
import com.smartrecruit.user.dto.UserInfoResponse;
import com.smartrecruit.user.entity.User;

import java.util.List;

public interface UserService {

    String login(LoginRequest request);

    String register(RegisterRequest request);

    UserInfoResponse getUserInfo(Long userId);

    User findByEmail(String email);

    List<UserInfoResponse> listAllUsers();
}