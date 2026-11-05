package com.smartrecruit.user.service;

import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;

/**
 * T173：{@code EmailService} 发信失败必须<b>抛出去</b>，不能只留一条日志。
 *
 * <h3>这组用例守的是什么</h3>
 * 改前 {@code sendResetEmail} 有 {@code @Async} 且只 {@code catch (MessagingException)}，
 * 于是 2026-11-04 当天实测：QQ 授权码失效 → 抛
 * {@code jakarta.mail.AuthenticationFailedException} → catch 抓不到 → 异常烂在异步线程，
 * 接口照旧回 200"已发送"。用户去邮箱等一封永远不来的信。
 *
 * <p>所以这里断言的不是"发信成功"，而是<b>失败时的类型</b>：
 * 调用方（{@code PasswordResetService}）拿到的必须是带 503 的 {@link BusinessException}，
 * 只有这样 {@code ResultStatusAdvice} 才能把它翻成 HTTP 503，前端才知道"没发出去"。
 *
 * <p><b>为什么用 {@code MailAuthenticationException} 而不是真的连 SMTP</b>：
 * 单测的目标是"异常有没有被吞"，不是"QQ 认不认这个授权码"。前者用桩就能精确复现，
 * 后者要消耗真实发信额度（本单上限 3 封，留给真机验收）。
 */
@ExtendWith(MockitoExtension.class)
class EmailServiceTest {

    @Mock
    private JavaMailSender mailSender;

    private EmailService emailService;

    @BeforeEach
    void setUp() {
        emailService = new EmailService(mailSender);
        // from 是 @Value 注入的字段，单测没有 Spring 容器，直接塞
        ReflectionTestUtils.setField(emailService, "from", "noreply@example.com");
        // createMimeMessage 要返回一个真实的 MimeMessage：helper 会往上写头/正文，
        // mock 出来的空对象在 setFrom/setTo 时会 NPE，测出来的失败不是我们想测的那个。
        // lenient 的原因：A4 要反过来让这个方法抛错，那条用例用不上这里的返回值，
        // 严格模式下会报 UnnecessaryStubbing（是 Mockito 的洁癖，不是代码问题）。
        lenient().when(mailSender.createMimeMessage())
                .thenReturn(new MimeMessage(Session.getInstance(new Properties())));
    }

    @Test
    @DisplayName("A1 发信成功：正常返回，不抛异常")
    void successDoesNotThrow() {
        emailService.sendResetEmail("864435669@qq.com", "http://127.0.0.1:8088/reset-password?token=abc");

        verify(mailSender).send(any(MimeMessage.class));
    }

    @Test
    @DisplayName("A2 授权码失效（MailAuthenticationException，RuntimeException）→ BusinessException 503")
    void authFailureBecomes503() {
        // 这一行就是 2026-11-04 的真实故障：Spring 把 jakarta 的
        // AuthenticationFailedException 包成 MailAuthenticationException，
        // 它是 Runtime 的 —— 改前那个 catch (MessagingException) 一个字都抓不到。
        willThrow(new MailAuthenticationException("535 Login Fail. Please enter your authorization code to login."))
                .given(mailSender).send(any(MimeMessage.class));

        assertThatThrownBy(() -> emailService.sendResetEmail("864435669@qq.com", "http://x/reset"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("重置邮件发送失败，请稍后重试或联系管理员")
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ResultCode.SERVICE_UNAVAILABLE.getCode());
    }

    @Test
    @DisplayName("A3 SMTP 发送失败（MailSendException）→ 同样是 503，不按异常类型分叉")
    void sendFailureBecomes503() {
        willThrow(new MailSendException("Mail server connection failed"))
                .given(mailSender).send(any(MimeMessage.class));

        assertThatThrownBy(() -> emailService.sendResetEmail("864435669@qq.com", "http://x/reset"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("A4 连 MimeMessage 都建不出来（配置坏了）→ 也是 503，不变成 500")
    void unexpectedFailureBecomes503() {
        // 改前：这类异常既不是 MessagingException，又没被任何人 catch，
        // 落到 GlobalExceptionHandler 的 handleRuntimeException 里变成 code=500
        // —— 用户看到"服务器内部错误"，而不是"邮件发不出去"，也不知道该找谁。
        // 用 createMimeMessage 抛错而不是"非法收件人"：Jakarta Mail 的
        // InternetAddress 默认**不严格校验**，`new InternetAddress("not-an-email")` 不会抛，
        // 拿它当反例测出来的是假绿。
        willThrow(new IllegalStateException("mail session 未配置"))
                .given(mailSender).createMimeMessage();

        assertThatThrownBy(() -> emailService.sendResetEmail("864435669@qq.com", "http://x/reset"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(503);
    }

    @Test
    @DisplayName("A5 对外的文案是固定话术：SMTP 的原始报错不外泄给前端")
    void failureMessageHidesSmtpDetail() {
        // 真实的 535 报错里带着登录账号等信息。它该进服务端日志（本类已 log.error），
        // 但**不能**顺着 BusinessException 回到前端 —— 那等于把内部账号送给任何
        // 能点"找回密码"的人。
        willThrow(new MailAuthenticationException("535 Login Fail. user=someone@example.com"))
                .given(mailSender).send(any(MimeMessage.class));

        assertThatThrownBy(() -> emailService.sendResetEmail("864435669@qq.com", "http://x/reset"))
                .hasMessage("重置邮件发送失败，请稍后重试或联系管理员")
                .hasMessageNotContaining("535")
                .hasMessageNotContaining("someone@example.com");
    }
}
