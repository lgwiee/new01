package com.smartrecruit.user.service;

import com.smartrecruit.user.dto.LoginRequest;
import com.smartrecruit.user.dto.OauthStatusResponse;
import com.smartrecruit.user.dto.RegisterRequest;
import com.smartrecruit.user.dto.UserInfoResponse;
import com.smartrecruit.user.entity.User;

import java.util.List;

public interface UserService {

    String login(LoginRequest request);

    /**
     * 注册新账号。
     *
     * @param clientIp 客户端 IP（由 Controller 层解析后传入，见 {@code UserController#clientIp}）。
     *                 本方法按它做 T79/F6 的注册频控 —— 注册本身就是在造新账号，
     *                 所以频控键只能是 IP，不能是账号。
     * @throws RegisterRateLimitedException 同一 IP 触发频控（Controller 翻成 HTTP 200 + code 429）
     */
    String register(RegisterRequest request, String clientIp);

    UserInfoResponse getUserInfo(Long userId);

    User findByEmail(String email);

    List<UserInfoResponse> listAllUsers();

    // ==================== 个人中心 ====================
    // 下面五个方法对应 Profile.vue 此前调不通的 5 个接口。

    /** 第三方（Gitee）绑定状态。 */
    OauthStatusResponse getOauthStatus(Long userId);

    /** 修改当前登录用户的邮箱，返回更新后的用户信息。 */
    UserInfoResponse updateEmail(Long userId, String email);

    /** 修改当前登录用户的用户名，返回更新后的用户信息。 */
    UserInfoResponse updateUsername(Long userId, String username);

    /** 校验密码是否正确（供"修改邮箱/用户名"前的身份确认使用）。 */
    boolean verifyPassword(Long userId, String rawPassword);

    /** 修改密码：先校验旧密码，通过后用 BCrypt 加密写入新密码。 */
    void changePassword(Long userId, String oldPassword, String newPassword);

    /** 修改用户状态：1=正常, 0=禁用（拉黑）。 */
    void updateStatus(Long userId, Integer status);

    /**
     * 删除用户。名下还有简历、匹配记录或第三方绑定时会拒绝，
     * 并给出具体的关联数量而不是笼统的"删除失败"。
     */
    void deleteUser(Long userId);
}