package com.smartrecruit.user.service.impl;

import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.common.utils.PasswordUtils;
import com.smartrecruit.user.dto.LoginRequest;
import com.smartrecruit.user.entity.User;
import com.smartrecruit.user.mapper.UserMapper;
import com.smartrecruit.user.mapper.UserRelationMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * T222 ①：<b>禁用账号不能拿到新令牌</b>，解封之后必须能登。
 *
 * <p>改前的问题：{@code login} 验完密码直接签发 JWT，<b>没看 status</b> ——
 * 管理端"禁用"只改了一个字段，对登录链路没有任何影响。
 *
 * <p>本类同时钉住一个容易被"顺手优化"掉的顺序约定：<b>先验密码、再看状态</b>。
 * 反过来的话，任何人只要知道邮箱就能通过"返回密码错误还是已禁用"探出
 * 这个账号存在且被封（枚举 + 状态泄露）。最后一条用例专门守这个顺序。
 */
@ExtendWith(MockitoExtension.class)
class UserServiceImplLoginT222Test {

    private static final String TEST_SECRET =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String RAW_PASSWORD = "Passw0rd!";
    private static final Long USER_ID = 31L;

    @Mock
    private UserMapper userMapper;
    @Mock
    private UserRelationMapper userRelationMapper;

    @BeforeAll
    static void initJwt() {
        try {
            JwtUtils.init(TEST_SECRET, null);
        } catch (IllegalStateException alreadyInitialized) {
            // 同一 JVM 里已有别的测试注入过密钥时沿用即可（JwtUtils 拒绝二次注入不同的密钥）。
            // 本类只要求"签发与校验同一把"。
        }
    }

    /** 每个用例显式构造，避免 @InjectMocks 把字段顺序当成契约。 */
    private UserServiceImpl newService() {
        return new UserServiceImpl(userMapper, userRelationMapper);
    }

    private User user(int status) {
        User user = new User();
        user.setId(USER_ID);
        user.setUsername("dsh");
        user.setEmail("dsh@example.com");
        user.setRole(0);
        user.setStatus(status);
        // 真实 BCrypt 摘要：这里要验的是"密码通过之后"的分支，不能拿假 hash 糊过去
        user.setPassword(PasswordUtils.encode(RAW_PASSWORD));
        return user;
    }

    private LoginRequest loginRequest(String password) {
        LoginRequest request = new LoginRequest();
        request.setEmail("dsh@example.com");
        request.setPassword(password);
        return request;
    }

    @Test
    @DisplayName("status=0（禁用）→ 拒绝登录，业务码 606，文案「账号已被禁用，请联系管理员」")
    void disabledUserCannotLogin() {
        UserServiceImpl svc = newService();
        when(userMapper.selectByEmail("dsh@example.com")).thenReturn(user(0));

        assertThatThrownBy(() -> svc.login(loginRequest(RAW_PASSWORD)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("账号已被禁用，请联系管理员")
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ResultCode.USER_DISABLED.getCode());
    }

    @Test
    @DisplayName("status=1（正常）→ 正常签发令牌，且令牌里的 userId 就是本人")
    void activeUserCanLogin() {
        UserServiceImpl svc = newService();
        when(userMapper.selectByEmail("dsh@example.com")).thenReturn(user(1));

        String token = svc.login(loginRequest(RAW_PASSWORD));

        assertThat(token).isNotBlank();
        assertThat(JwtUtils.getUserId(token)).isEqualTo(USER_ID);
        assertThat(JwtUtils.getRole(token)).isEqualTo("0");
    }

    @Test
    @DisplayName("解封后（0 → 1）立刻能登录 —— 禁用期间被拒、解封后拿到令牌")
    void unblockedUserCanLoginAgain() {
        UserServiceImpl svc = newService();
        when(userMapper.selectByEmail("dsh@example.com")).thenReturn(user(0));
        assertThatThrownBy(() -> svc.login(loginRequest(RAW_PASSWORD)))
                .isInstanceOf(BusinessException.class);

        // 管理端点"解封"：同一条记录 status 改回 1（这里用新的 stub 模拟下一次查询读到的值）
        when(userMapper.selectByEmail("dsh@example.com")).thenReturn(user(1));
        String token = svc.login(loginRequest(RAW_PASSWORD));

        assertThat(token).isNotBlank();
        assertThat(JwtUtils.getUserId(token)).isEqualTo(USER_ID);
    }

    @Test
    @DisplayName("密码错误 + 账号已禁用 → 报 602（密码错误），不泄露'该账号已被禁用'")
    void wrongPasswordDoesNotLeakDisabledStatus() {
        UserServiceImpl svc = newService();
        when(userMapper.selectByEmail("dsh@example.com")).thenReturn(user(0));

        assertThatThrownBy(() -> svc.login(loginRequest("wrong-password")))
                .isInstanceOf(BusinessException.class)
                .hasMessage("密码错误")
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ResultCode.PASSWORD_ERROR.getCode());
    }
}
