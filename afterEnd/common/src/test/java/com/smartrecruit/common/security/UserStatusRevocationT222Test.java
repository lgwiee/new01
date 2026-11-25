package com.smartrecruit.common.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.utils.JwtUtils;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T222 ①：<b>禁用之前签发的令牌必须失效</b>、解封之后必须恢复。
 *
 * <p>测的是两道过滤器（业务闸门 + 管理员闸门）对 {@link UserStatusChecker} 结果的处理，
 * 用桩替换真实查询 —— 不连数据库、不起 Spring 上下文。
 *
 * <p>为什么这条测试值得单独写：JWT 是无状态的，"令牌没过期"和"账号还能用"是两件事。
 * 本单之前这两件事被混成了一件，于是<b>管理端点完"禁用"之后，对方手上那枚令牌
 * 还能用满 7 天</b>。下面的用例把"禁用 → 401"钉住，将来谁把这段吊销检查删掉都会红。
 */
class UserStatusRevocationT222Test {

    /** 与其它测试共用的同一把测试密钥（JwtUtils 拒绝二次注入不同的密钥）。 */
    private static final String TEST_SECRET =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private static final Long USER_ID = 7L;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeAll
    static void initJwt() {
        try {
            JwtUtils.init(TEST_SECRET, null);
        } catch (IllegalStateException alreadyInitialized) {
            // common 模块里 AdminAuditAspectT217Test 也用 @BeforeAll 注入过密钥，而且用的是另一把。
            // JwtUtils 刻意"拒绝二次注入不同的密钥"（防运行时换锁），所以这里只要求
            // 签发与校验用的是同一把 —— 已注入的那把同样满足本类断言。
        }
    }

    private String disabledUserToken() {
        // 关键：这枚令牌是"禁用**之前**"签发的 —— 签名完全合法、未过期。
        return JwtUtils.TOKEN_PREFIX + JwtUtils.generateToken(USER_ID, "banned-user", "0");
    }

    private String disabledAdminToken() {
        return JwtUtils.TOKEN_PREFIX + JwtUtils.generateToken(USER_ID, "banned-admin", "1");
    }

    /** 桩：只按测试需要回答状态，不碰数据库。 */
    private static UserStatusChecker checker(UserStatusChecker.Status status) {
        return userId -> status;
    }

    private LoginRequiredAuthFilter loginFilter(UserStatusChecker.Status status) {
        return new LoginRequiredAuthFilter(objectMapper,
                List.of(LoginRequiredAuthFilter.rule("*", "/api/**")),
                List.of(LoginRequiredAuthFilter.rule("POST", "/api/user/login")),
                checker(status));
    }

    private MockHttpServletRequest request(String token, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        if (token != null) {
            request.addHeader(JwtUtils.HEADER_NAME, token);
        }
        return request;
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("禁用账号拿着合法令牌访问业务接口 → 401 + 业务码 606（不再放行到 Controller）")
    void disabledUserTokenIsRejected() throws Exception {
        AtomicBoolean reached = new AtomicBoolean(false);
        FilterChain chain = (req, res) -> reached.set(true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        loginFilter(UserStatusChecker.Status.DISABLED)
                .doFilterInternal(request(disabledUserToken(), "/api/user/info"), response, chain);

        assertThat(reached).as("被禁用的身份不该走到业务层").isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(body(response).get("code").asInt()).isEqualTo(606);
        assertThat(body(response).get("message").asText()).isEqualTo("账号已被禁用，请联系管理员");
    }

    @Test
    @DisplayName("同一枚令牌，账号解封后（ACTIVE）→ 正常放行")
    void unblockedUserTokenPasses() throws Exception {
        AtomicBoolean reached = new AtomicBoolean(false);
        FilterChain chain = (req, res) -> reached.set(true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        loginFilter(UserStatusChecker.Status.ACTIVE)
                .doFilterInternal(request(disabledUserToken(), "/api/user/info"), response, chain);

        assertThat(reached).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("状态查不出来（UNKNOWN）→ 放行并留痕，不能因一次查询失败把全站踢下线")
    void unknownStatusFailsOpen() throws Exception {
        AtomicBoolean reached = new AtomicBoolean(false);
        FilterChain chain = (req, res) -> reached.set(true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        loginFilter(UserStatusChecker.Status.UNKNOWN)
                .doFilterInternal(request(disabledUserToken(), "/api/user/info"), response, chain);

        assertThat(reached).as("fail-open 是本单写明的取舍：鉴权不因附加检查故障而全站瘫痪").isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("被禁用的管理员也不能继续调管理端接口 → 401 + 606")
    void disabledAdminIsRejected() throws Exception {
        AtomicBoolean reached = new AtomicBoolean(false);
        FilterChain chain = (req, res) -> reached.set(true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        AdminOnlyAuthFilter filter = new AdminOnlyAuthFilter(objectMapper,
                List.of(AdminOnlyAuthFilter.rule("*", "/api/admin/**")),
                checker(UserStatusChecker.Status.DISABLED));

        filter.doFilterInternal(request(disabledAdminToken(), "/api/admin/users"), response, chain);

        assertThat(reached).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(body(response).get("code").asInt()).isEqualTo(606);
    }

    @Test
    @DisplayName("没接吊销检查（checker=null）时行为与改前一致 —— 只验签名")
    void withoutCheckerBehavesAsBefore() throws Exception {
        AtomicBoolean reached = new AtomicBoolean(false);
        FilterChain chain = (req, res) -> reached.set(true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        new LoginRequiredAuthFilter(objectMapper,
                List.of(LoginRequiredAuthFilter.rule("*", "/api/**")),
                List.of())
                .doFilterInternal(request(disabledUserToken(), "/api/user/info"), response, chain);

        assertThat(reached).isTrue();
    }
}
