package com.smartrecruit.user.service;

import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

/**
 * 重置密码邮件发送（T173）。
 *
 * <h3>改前为什么会"接口 200、邮件一封没到"</h3>
 * 原来这个方法挂了 {@code @Async}，并且只 {@code catch (MessagingException)}：
 * <ol>
 *   <li><b>catch 抓不住真正的失败</b>：SMTP 授权码失效时 QQ 抛的是
 *       {@code jakarta.mail.AuthenticationFailedException}，
 *       它是 {@code jakarta.mail.MessagingException} 的<b>同名不同物</b>——
 *       Spring 的 {@code MailAuthenticationException} / {@code MailSendException} /
 *       {@code MailParseException} 全都继承自 {@code org.springframework.mail.MailException}，
 *       而 {@code MailException} 继承的是 {@code NestedRuntimeException}（RuntimeException）。
 *       所以 {@code MessagingException} 只覆盖 {@code MimeMessageHelper} 那一层，
 *       <b>真正的发信失败一律漏网</b>。</li>
 *   <li><b>@Async 把异常吞进异步线程</b>：异常发生后只剩一条没人看的堆栈，
 *       而调用方（{@code PasswordResetController}）早已返回
 *       {@code 200「若该邮箱已注册，重置链接已发送至您的邮箱」}，
 *       用户去邮箱等一封永远不会来的信。</li>
 * </ol>
 *
 * <h3>T173 的两处改法</h3>
 * <ul>
 *   <li><b>{@code catch (Exception)}</b>：不再区分"邮件库的异常"和"Spring 包的异常"——
 *       对调用方来说它们都是同一件事：<b>这封信没发出去</b>。</li>
 *   <li><b>去掉 {@code @Async}，改成同步发送</b>：只有同步，异常才能顺着调用栈
 *       变成 503 回到前端。工单里的备选是"加开关 {@code mail.send-async} 默认 false"，
 *       这里没加——一个默认关闭、几乎不会被打开的开关，等于多一条<b>没有验收覆盖</b>的
 *       代码路径，而它一旦被打开就原样恢复了本单要修的那个 bug（失败又一次只进日志）。
 *       真要异步，得配工单里的方案 B（落 {@code send_status} 让前端能查），那是另一单。</li>
 * </ul>
 *
 * <p><b>同步的代价</b>：{@code /reset/send} 会从"立刻返回"变成"等 SMTP 回话"，
 * 正常 1~3 秒。所以 {@code application.yaml} 里必须配
 * {@code connectiontimeout/readtimeout/writetimeout}=5s —— 否则 SMTP 卡住时
 * 这个请求会跟着卡到 TCP 默认超时（分钟级），比"等不到的邮件"更糟。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmailService {

    private final JavaMailSender mailSender;

    @Value("${spring.mail.username}")
    private String from;

    /**
     * 发送重置密码邮件。<b>同步</b>：成功才正常返回，失败一律抛
     * {@link BusinessException}（503），由 {@code ResultStatusAdvice} 翻成真 HTTP 503。
     *
     * <p><b>为什么不自己接住异常再返回 boolean</b>：调用方需要"发信失败"和"发信成功"
     * 两种结果，返回 boolean 会让每个调用点都写一遍 {@code if (!ok) throw ...}，
     * 漏写一处就又是一次静默失败。抛异常是编译期就逼着调用方处理的形式。
     *
     * <p><b>日志里记什么</b>：异常类型 + 消息 + 收件人。<b>不记</b> {@code spring.mail.password}
     * （授权码不落任何文件、也不进日志）。QQ 的 535 原文里不带授权码，
     * 那句 {@code Login Fail. Please enter your authorization code to login} 是排查的关键线索，
     * 保留原样。
     */
    public void sendResetEmail(String to, String resetUrl) {
        send(to, "重置您的密码", buildEmailContent(resetUrl),
                "重置密码邮件", "重置邮件发送失败，请稍后重试或联系管理员");
    }

    /**
     * 发送 6 位验证码邮件（T174）。
     *
     * <p><b>为什么单独一个方法而不是拼进 {@link #sendResetEmail}</b>：两封邮件的主题、
     * 排版、有效期文案都不同，但<b>发送与失败处理必须完全一致</b>——
     * 所以这里只换"信的内容"，收发信/异常/耗时日志全走下面那个私有的 {@link #send}。
     * 复制一遍 try-catch 是这一单最容易犯的错：T173 修好的"失败必须抛 503"会被复制的那份
     * 悄悄退化成"只打日志"。
     *
     * <p><b>验证码不进日志</b>：{@code code} 只出现在邮件正文里，
     * 本方法与 {@link #send} 的日志行都不接收它（{@code send} 只拿到已经排版好的 HTML），
     * 所以不存在"顺手 log 一下参数"把明文码写进磁盘的可能。
     */
    public void sendResetCodeEmail(String to, String code) {
        send(to, "重置密码验证码", buildCodeEmailContent(code),
                "重置密码验证码邮件", "验证码邮件发送失败，请稍后重试或联系管理员");
    }

    private void send(String to, String subject, String html, String label, String failureMessage) {
        long startedAt = System.currentTimeMillis();
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");

            helper.setFrom(from);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(html, true);

            mailSender.send(message);
            // 带上耗时：同步发信之后，/reset/send 的响应时间就等于这个数。
            // 实测过一次 34s（2026-11-05），而 DNS/TCP/TLS 加起来不到 1s ——
            // 没有这个数就只能靠猜。运维看日志自己能判断"是 SMTP 慢还是本服务慢"。
            log.info("{}已发送至：{}，耗时 {} ms", label, to, System.currentTimeMillis() - startedAt);
        } catch (Exception e) {
            // 打完整堆栈：这条是本单唯一的可观测入口。
            // 认证失败、连接超时、收件人非法都要能在这里一眼看出是哪一类。
            log.error("发送{}失败：to={}，耗时 {} ms，类型={}，原因={}",
                    label, to, System.currentTimeMillis() - startedAt, e.getClass().getName(), e.getMessage(), e);
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, failureMessage);
        }
    }

    /**
     * 验证码邮件的正文（T174）。
     *
     * <p>正文里<b>必须</b>写清"5 分钟内有效"和"如非本人操作请忽略"：
     * 验证码在 Redis 里就是 300 秒，邮件里若不写，用户按链接通道的"1 小时"经验去理解，
     * 会在第 6 分钟理直气壮地说"你们的码不能用"。
     */
    private String buildCodeEmailContent(String code) {
        return """
                <div style="max-width:600px;margin:0 auto;padding:20px;">
                    <h2 style="color:#1E40AF;">Nova Console - 密码重置验证码</h2>
                    <p>您好，</p>
                    <p>您正在重置密码，验证码如下（<b>5 分钟内有效</b>）：</p>
                    <div style="font-size:32px;letter-spacing:8px;font-weight:700;color:#1E40AF;
                                background:#F1F5F9;padding:16px 24px;border-radius:8px;
                                display:inline-block;margin:12px 0;">%s</div>
                    <p style="color:#94a3b8;font-size:13px;">请回到网页输入这 6 位数字。如非本人操作，请忽略此邮件，您的密码不会被修改。</p>
                </div>
                """.formatted(code);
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
