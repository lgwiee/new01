package com.smartrecruit.user.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class EmailService {

    private final JavaMailSender mailSender;

    @Value("${spring.mail.username}")
    private String from;

    @Async
    public void sendResetEmail(String to, String resetUrl) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");

            helper.setFrom(from);
            helper.setTo(to);
            helper.setSubject("重置您的密码");
            helper.setText(buildEmailContent(resetUrl), true);

            mailSender.send(message);
            log.info("重置密码邮件已发送至：{}", to);
        } catch (MessagingException e) {
            log.error("发送重置密码邮件失败：{}", e.getMessage());
            throw new RuntimeException("邮件发送失败，请稍后重试");
        }
    }

    private String buildEmailContent(String resetUrl) {
        return """
                <div style="max-width:600px;margin:0 auto;padding:20px;">
                    <h2 style="color:#1E40AF;">Nova Console - 密码重置</h2>
                    <p>您好，</p>
                    <p>请点击以下按钮重置您的密码（链接 1 小时内有效）：</p>
                    <a href="%s" style="display:inline-block;padding:12px 24px;background:#1E40AF;color:#fff;text-decoration:none;border-radius:6px;margin:16px 0;">
                        重置密码
                    </a>
                    <p style="color:#94a3b8;font-size:13px;">如非本人操作，请忽略此邮件。</p>
                </div>
                """.formatted(resetUrl);
    }
}
