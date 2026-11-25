package com.smartrecruit.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.user.entity.User;
import com.smartrecruit.user.entity.UserOauth;
import com.smartrecruit.user.mapper.UserMapper;
import com.smartrecruit.user.mapper.UserOauthMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class GiteeOAuthService {

    private final UserMapper userMapper;
    private final UserOauthMapper userOauthMapper;

    @Value("${gitee.client-id}")
    private String clientId;

    @Value("${gitee.client-secret}")
    private String clientSecret;

    private static final String TOKEN_URL = "https://gitee.com/oauth/token";
    private static final String USER_INFO_URL = "https://gitee.com/api/v5/user";

    private final RestTemplate restTemplate = new RestTemplate();

    /**
     * Gitee OAuth 登录
     */
    public String loginByGitee(String code) {
        // 1. 用 code 换 access_token
        String accessToken = getAccessToken(code);
        log.info("Gitee access_token 获取成功");

        // 2. 获取 Gitee 用户信息
        Map<String, Object> giteeUser = getGiteeUserInfo(accessToken);
        String openId = String.valueOf(giteeUser.get("id"));
        String name = (String) giteeUser.getOrDefault("name", "Gitee用户");
        String avatarUrl = (String) giteeUser.get("avatar_url");

        // 3. 查 user_oauth 表
        LambdaQueryWrapper<UserOauth> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(UserOauth::getProvider, "gitee")
               .eq(UserOauth::getOpenId, openId);
        UserOauth existing = userOauthMapper.selectOne(wrapper);

        User user;
        if (existing != null) {
            // 已绑定，直接查用户
            user = userMapper.selectById(existing.getUserId());
            // 更新 token
            existing.setAccessToken(accessToken);
            existing.setExpiresAt(LocalDateTime.now().plusDays(7));
            userOauthMapper.updateById(existing);
        } else {
            // 新用户，创建 sys_user
            user = new User();
            user.setUsername("user_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8));
            user.setPassword(null);
            user.setRole(0);
            user.setStatus(1);
            user.setAvatarUrl(avatarUrl);
            user.setCreatedAt(LocalDateTime.now());
            user.setUpdatedAt(LocalDateTime.now());
            userMapper.insert(user);

            // 写入 user_oauth
            UserOauth oauth = new UserOauth();
            oauth.setUserId(user.getId());
            oauth.setProvider("gitee");
            oauth.setOpenId(openId);
            oauth.setAccessToken(accessToken);
            oauth.setExpiresAt(LocalDateTime.now().plusDays(7));
            oauth.setCreatedAt(LocalDateTime.now());
            userOauthMapper.insert(oauth);
        }

        // 4. 生成 JWT
        // ── T222 ①：第三方登录也是"登录"，同样要过禁用闸门 ────────────────────────
        // 漏掉这里的话，①只说"登录被拒"是做不到的：账号被禁用后改用 Gitee 入口
        // 仍然能拿到一枚全新的有效令牌，然后拿它去访问所有业务接口。
        // 顺序与 UserServiceImpl.login 一致：密码（这里是 OAuth 已验过的身份）→ 状态。
        if (user == null) {
            // 绑定关系还在、但 sys_user 那行已被删除：给业务码而不是让下面的 getUsername() NPE。
            throw new BusinessException(ResultCode.USER_NOT_FOUND);
        }
        if (user.getStatus() != null && user.getStatus() == 0) {
            log.warn("禁用账号尝试 Gitee 登录被拒：userId={}", user.getId());
            throw new BusinessException(ResultCode.USER_DISABLED);
        }
        return JwtUtils.generateToken(user.getId(), user.getUsername(), user.getRole().toString());
    }

    private String getAccessToken(String code) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);

        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        body.add("grant_type", "authorization_code");
        body.add("code", code);
        body.add("client_id", clientId);
        body.add("client_secret", clientSecret);
        body.add("redirect_uri", "http://localhost:5173/oauth/callback");

        HttpEntity<MultiValueMap<String, String>> request = new HttpEntity<>(body, headers);
        ResponseEntity<Map> response = restTemplate.postForEntity(TOKEN_URL, request, Map.class);

        if (response.getBody() != null && response.getBody().get("access_token") != null) {
            return (String) response.getBody().get("access_token");
        }
        throw new RuntimeException("获取 Gitee access_token 失败");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> getGiteeUserInfo(String accessToken) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + accessToken);
        HttpEntity<Void> request = new HttpEntity<>(headers);

        ResponseEntity<Map> response = restTemplate.exchange(
                USER_INFO_URL + "?access_token=" + accessToken,
                HttpMethod.GET, request, Map.class);

        return response.getBody();
    }
}
