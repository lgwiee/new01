package com.smartrecruit.user.service.impl;

import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.user.entity.PasswordResetToken;
import com.smartrecruit.user.entity.User;
import com.smartrecruit.user.mapper.PasswordResetTokenMapper;
import com.smartrecruit.user.mapper.UserMapper;
import com.smartrecruit.user.service.EmailService;
import com.smartrecruit.user.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * T173：找回密码的四条硬性行为。
 *
 * <h3>为什么这四条必须在单测里锁住</h3>
 * 它们全部是"不报错、只是行为悄悄退化"的类型，真机验收一次只能看到一次结果：
 * <ol>
 *   <li><b>先发信后入库</b>：顺序一旦退回"先 INSERT 再发信"，发信失败就会在库里
 *       留下一条永远用不上的 token —— 2026-11-04 当天库里就躺了一条。接口回的仍是 200，
 *       没有任何报错，只有翻库才发现。</li>
 *   <li><b>空/坏邮箱不查库</b>：退回 {@code findByEmail(null)} 不会报错，
 *       只是每次垃圾请求都往数据库打一次查询，且给了"这个邮箱被查过"的探测信号。</li>
 *   <li><b>60 秒去重</b>：失效的表现是"能发出去"——功能完全正常，只是能被刷。</li>
 *   <li><b>失败要抛</b>：如果只返回不抛，前端收不到 503，又变成"已发送，请查收"。</li>
 * </ol>
 *
 * <p>这四条都是 {@code PasswordResetService} 的内部时序，只能在这一层测：
 * 走 MockMvc 需要 Spring 上下文 + MySQL + Redis，走真机每验一条烧一封真信（上限 3 封）。
 */
@ExtendWith(MockitoExtension.class)
class PasswordResetServiceTest {

    private static final String EMAIL = "864435669@qq.com";
    private static final String FRONTEND = "http://127.0.0.1:8088";

    @Mock
    private PasswordResetTokenMapper tokenMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private UserService userService;
    @Mock
    private EmailService emailService;

    private PasswordResetService passwordResetService;

    @BeforeEach
    void setUp() {
        passwordResetService = new PasswordResetService(tokenMapper, userMapper, userService, emailService);
        ReflectionTestUtils.setField(passwordResetService, "frontendUrl", FRONTEND);
        // T203：响应下限默认 2500ms，这里关掉 —— 否则 B3/B4/B6/B7/B8/B9 每个都要真睡 2.5 秒。
        // 拉平逻辑本身由 B10/B11 用真实计时单独覆盖（把下限调到几百毫秒来测）。
        ReflectionTestUtils.setField(passwordResetService, "responseFloorMs", 0L);
    }

    private static long elapsed(Runnable action) {
        long startedAt = System.currentTimeMillis();
        action.run();
        return System.currentTimeMillis() - startedAt;
    }

    private static User userWithPassword() {
        User user = new User();
        user.setId(68L);
        user.setEmail(EMAIL);
        user.setPassword("$2a$10$hashed");
        return user;
    }

    // ── ① 空 / 格式错：不查库、不发信、不报错（防枚举）──────────────────────────

    @Test
    @DisplayName("B1 邮箱为空：直接成功返回，一次库都不查")
    void blankEmailTouchesNothing() {
        assertThatCode(() -> passwordResetService.sendResetLink("  ")).doesNotThrowAnyException();

        // 关键断言是"没查库"：改前这里是 findByEmail(null)
        verifyNoInteractions(userService, tokenMapper, emailService);
    }

    @Test
    @DisplayName("B2 邮箱格式不合法：同样不查库，也不告诉调用方它不合法")
    void malformedEmailTouchesNothing() {
        assertThatCode(() -> passwordResetService.sendResetLink("not-an-email"))
                .doesNotThrowAnyException();

        verifyNoInteractions(userService, tokenMapper, emailService);
    }

    // ── ② 用户不存在 / 三方登录账号：静默成功 ──────────────────────────────────

    @Test
    @DisplayName("B3 邮箱未注册：返回成功但既不发信也不入库")
    void unknownEmailSendsNothing() {
        given(userService.findByEmail(EMAIL)).willReturn(null);

        assertThatCode(() -> passwordResetService.sendResetLink(EMAIL)).doesNotThrowAnyException();

        verifyNoInteractions(emailService);
        verify(tokenMapper, never()).insert(any(PasswordResetToken.class));
    }

    @Test
    @DisplayName("B4 账号没有本地密码（纯三方登录）：不发信、不入库")
    void oauthOnlyUserSendsNothing() {
        User user = userWithPassword();
        user.setPassword(null);
        given(userService.findByEmail(EMAIL)).willReturn(user);

        passwordResetService.sendResetLink(EMAIL);

        verifyNoInteractions(emailService);
        verify(tokenMapper, never()).insert(any(PasswordResetToken.class));
    }

    // ── ③ 发信失败：抛 503、**不落脏 token** ─────────────────────────────────

    @Test
    @DisplayName("B5 发信失败：抛 BusinessException(503)，token 表零新增")
    void mailFailureLeavesNoToken() {
        given(userService.findByEmail(EMAIL)).willReturn(userWithPassword());
        willThrow(new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "重置邮件发送失败，请稍后重试或联系管理员"))
                .given(emailService).sendResetEmail(anyString(), anyString());

        assertThatThrownBy(() -> passwordResetService.sendResetLink(EMAIL))
                .isInstanceOf(BusinessException.class)
                .hasMessage("重置邮件发送失败，请稍后重试或联系管理员");

        // 本单的核心一行：失败路径上不该有任何 INSERT
        verify(tokenMapper, never()).insert(any(PasswordResetToken.class));
    }

    @Test
    @DisplayName("B6 成功路径：先发信、后入库，两边的 token 是同一个")
    void successSendsBeforeInsert() {
        given(userService.findByEmail(EMAIL)).willReturn(userWithPassword());

        passwordResetService.sendResetLink(EMAIL);

        // 顺序：send 必须在 insert 之前。反过来一旦发信失败就会留下脏 token。
        InOrder order = inOrder(emailService, tokenMapper);
        order.verify(emailService).sendResetEmail(anyString(), anyString());
        order.verify(tokenMapper).insert(any(PasswordResetToken.class));

        ArgumentCaptor<String> url = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendResetEmail(anyString(), url.capture());
        ArgumentCaptor<PasswordResetToken> saved = ArgumentCaptor.forClass(PasswordResetToken.class);
        verify(tokenMapper).insert(saved.capture());

        String token = saved.getValue().getToken();
        assertThat(token).isNotBlank();
        assertThat(saved.getValue().getUserId()).isEqualTo(68L);
        assertThat(saved.getValue().getUsed()).isZero();
        assertThat(saved.getValue().getExpiresAt()).isAfter(java.time.LocalDateTime.now());
        // 邮件里点开的链接必须带着"将要入库的那条 token"，否则用户点进去是"链接无效"
        assertThat(url.getValue()).isEqualTo(FRONTEND + "/reset-password?token=" + token);
    }

    // ── ④ 60 秒去重 vs. 失败后允许立即重试 ───────────────────────────────────

    @Test
    @DisplayName("B7 60 秒内连发两次：第二次不发信、不入库（防轰炸）")
    void secondRequestWithin60sIsSkipped() {
        given(userService.findByEmail(EMAIL)).willReturn(userWithPassword());

        passwordResetService.sendResetLink(EMAIL);
        passwordResetService.sendResetLink(EMAIL);

        verify(emailService, times(1)).sendResetEmail(anyString(), anyString());
        verify(tokenMapper, times(1)).insert(any(PasswordResetToken.class));
    }

    @Test
    @DisplayName("B8 发信失败后立即重试：不被 60 秒窗口挡住（占位要撤销）")
    void failedSendDoesNotBlockRetry() {
        given(userService.findByEmail(EMAIL)).willReturn(userWithPassword());
        // 第一次炸、第二次正常 —— 模拟"管理员刚把授权码改回来"
        doThrow(new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "重置邮件发送失败，请稍后重试或联系管理员"))
                .doNothing()
                .when(emailService).sendResetEmail(anyString(), anyString());

        assertThatThrownBy(() -> passwordResetService.sendResetLink(EMAIL))
                .isInstanceOf(BusinessException.class);

        // 若失败时没把占位删掉，这次调用会被当成"60 秒内重复"直接返回，
        // 用户明明收到了"稍后重试"的提示，重试却毫无反应 —— 比不提示更糟。
        passwordResetService.sendResetLink(EMAIL);

        verify(emailService, times(2)).sendResetEmail(anyString(), anyString());
        verify(tokenMapper, times(1)).insert(any(PasswordResetToken.class));
    }

    @Test
    @DisplayName("B9 邮箱大小写不同视为同一个邮箱（去重键统一小写）")
    void rateLimitKeyIsCaseInsensitive() {
        given(userService.findByEmail(anyString())).willReturn(userWithPassword());

        passwordResetService.sendResetLink("864435669@QQ.com");
        passwordResetService.sendResetLink("864435669@qq.com");

        verify(emailService, times(1)).sendResetEmail(anyString(), anyString());
    }

    // ── ⑤ T203：防枚举的耗时对齐 ──────────────────────────────────────────────

    @Test
    @DisplayName("B10 存在/不存在都被拉到同一下限（快 SMTP 下也不能有差值）")
    void bothPathsHonorResponseFloor() {
        // 下限调到 400ms，模拟"发信只要几十毫秒"的快网环境。
        // 这正是"只给不存在分支加延时"修不好的场景：那样存在≈20ms、不存在=400ms，
        // 比值 20 倍 —— 侧信道只是从"慢=存在"翻转成"慢=不存在"。
        ReflectionTestUtils.setField(passwordResetService, "responseFloorMs", 400L);
        given(userService.findByEmail(EMAIL)).willReturn(userWithPassword());
        given(userService.findByEmail("nobody_t203@example.com")).willReturn(null);

        long existing = elapsed(() -> passwordResetService.sendResetLink(EMAIL));
        long absent = elapsed(() -> passwordResetService.sendResetLink("nobody_t203@example.com"));

        // 两条都必须真的等到下限（这也顺带证明"不存在"那条确实睡了，不是漏调）
        assertThat(existing).isBetween(400L, 900L);
        assertThat(absent).isBetween(400L, 900L);
        // 工单判据：差值 < 300ms。这里给 200ms，比工单更严。
        assertThat(Math.abs(existing - absent)).isLessThan(200L);
    }

    @Test
    @DisplayName("B11 发信本身慢于下限时不再追加等待（下限是地板，不是每次加 2.5 秒）")
    void floorDoesNotAddDelayWhenSendIsSlower() {
        ReflectionTestUtils.setField(passwordResetService, "responseFloorMs", 150L);
        given(userService.findByEmail(EMAIL)).willReturn(userWithPassword());
        // 发信本身占 300ms，已经超过 150ms 的下限
        org.mockito.BDDMockito.willAnswer(invocation -> {
            Thread.sleep(300);
            return null;
        }).given(emailService).sendResetEmail(anyString(), anyString());

        long cost = elapsed(() -> passwordResetService.sendResetLink(EMAIL));

        // 只应看到 300ms 左右（发信本身），不该变成 300+150
        assertThat(cost).isBetween(300L, 450L);
    }
}
