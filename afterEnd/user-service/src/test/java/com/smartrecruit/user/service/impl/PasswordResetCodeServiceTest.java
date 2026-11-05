package com.smartrecruit.user.service.impl;

import com.smartrecruit.common.exception.BusinessException;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.smartrecruit.user.entity.User;
import com.smartrecruit.user.mapper.UserMapper;
import com.smartrecruit.user.service.EmailService;
import com.smartrecruit.user.service.UserService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * T174：验证码通道的十四条硬性行为。
 *
 * <h3>为什么这些必须落在单测里，而不是靠真机点一遍</h3>
 * 这一单的验收里，有<b>五条</b>是"上线后出了问题也看不出来"的类型：
 * <ol>
 *   <li><b>只存哈希</b>：存明文码功能完全正常，只有翻 Redis 才发现；</li>
 *   <li><b>5 次上限</b>：没有上限也能用，只是能被爆破（90 万种，按 5 次/5 分钟算要 17 年；不设上限则 5 分钟）；</li>
 *   <li><b>60 秒频控</b>：失效的表现是"能发出去"，功能依旧正常；</li>
 *   <li><b>发信失败回滚</b>：不回滚 = 用户永远不知道的码留在 Redis 里 + 504 秒内不能再发；</li>
 *   <li><b>票一次性</b>：不一次性也能改密码，只是同一张票可以改两次 —— 转发给别人就能改。</li>
 * </ol>
 * 真机只能验一次结果，且每次都要发真邮件（工单上限 3 封）。所以时序类断言全部放在这一层。
 *
 * <h3>Redis 怎么模拟</h3>
 * 不引 embedded-redis（新依赖 = 新变量），也不 mock 到"只验证调用次数"那种程度
 * （那样测不出"码到底存了什么"）。这里给 {@link ValueOperations} 挂一个<b>内存字典</b>的
 * 默认应答：{@code get/set/setIfAbsent/getAndDelete/increment} 的行为与 Redis 语义一致，
 * 于是断言可以直接读"Redis 里现在是什么"。
 * <p><b>TTL 不真实过期</b>：只记录"设置时给的 Duration"。所以"过期"这条用
 * "键不存在"来模拟 —— 与 TTL 到期后的真实表现等价（Redis 过期后 {@code GET} 就是 nil）。
 */
@ExtendWith(MockitoExtension.class)
class PasswordResetCodeServiceTest {

    private static final String EMAIL = "864435669@qq.com";
    /** 键统一小写（邮箱大小写不敏感），见 service 注释。 */
    private static final String KEY = EMAIL.toLowerCase(Locale.ROOT);
    private static final long USER_ID = 68L;

    private static final String K_CODE = PasswordResetCodeService.KEY_CODE + KEY;
    private static final String K_TRY = PasswordResetCodeService.KEY_TRY + KEY;
    private static final String K_CD = PasswordResetCodeService.KEY_CD + KEY;

    @Mock
    private StringRedisTemplate redis;
    @Mock
    private UserMapper userMapper;
    @Mock
    private UserService userService;
    @Mock
    private EmailService emailService;

    /** 假的 Redis 值空间：key → value。 */
    private final Map<String, String> store = new HashMap<>();
    /** 假的 TTL 记录：key → 最后一次设置的时长。 */
    private final Map<String, Duration> ttls = new HashMap<>();

    private PasswordResetCodeService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        // ── MyBatis-Plus 的 lambda 缓存必须手动建一次 ─────────────────────────────
        // 生产代码里 `LambdaUpdateWrapper.set(User::getPassword, ...)` 要靠 MP 的
        // TableInfo 缓存把方法引用翻成列名，而这份缓存平时由 Mapper 扫描时写入。
        // 纯 Mockito 单测里没有 MyBatis 上下文 ⇒ 不初始化就会抛
        // `can not find lambda cache for this entity [User]`，
        // 看着像业务代码坏了，其实只是测试环境少了一步。
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "t174-test"), User.class);

        ValueOperations<String, String> ops =
                (ValueOperations<String, String>) mock(ValueOperations.class, this::fakeRedis);
        lenient().when(redis.opsForValue()).thenReturn(ops);
        lenient().when(redis.delete(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            ttls.remove(key);
            return store.remove(key) != null;
        });
        lenient().when(redis.expire(anyString(), any(Duration.class))).thenAnswer(inv -> {
            ttls.put(inv.getArgument(0), inv.getArgument(1));
            return true;
        });
        lenient().when(userMapper.update(isNull(), any())).thenReturn(1);

        service = new PasswordResetCodeService(redis, userMapper, userService, emailService);
    }

    /** 内存版 Redis：实现本服务真正用到的五个命令，语义与真实 Redis 对齐。 */
    private Object fakeRedis(InvocationOnMock invocation) {
        String method = invocation.getMethod().getName();
        Object[] args = invocation.getArguments();
        switch (method) {
            case "get":
                return store.get((String) args[0]);
            case "set": {
                String key = (String) args[0];
                store.put(key, (String) args[1]);
                if (args.length == 3 && args[2] instanceof Duration ttl) {
                    ttls.put(key, ttl);
                }
                return null;
            }
            case "setIfAbsent": {
                String key = (String) args[0];
                if (store.containsKey(key)) {
                    return false;                       // NX 语义：已存在就不写
                }
                store.put(key, (String) args[1]);
                if (args.length == 3 && args[2] instanceof Duration ttl) {
                    ttls.put(key, ttl);
                }
                return true;
            }
            case "getAndDelete": {
                String key = (String) args[0];
                ttls.remove(key);
                return store.remove(key);               // GETDEL：读到即删（一次性）
            }
            case "increment": {
                String key = (String) args[0];
                long next = Long.parseLong(store.getOrDefault(key, "0")) + 1;
                store.put(key, String.valueOf(next));
                return next;
            }
            default:
                throw new UnsupportedOperationException("测试桩未模拟的 Redis 命令：" + method);
        }
    }

    private static User registeredUser() {
        User user = new User();
        user.setId(USER_ID);
        user.setEmail(EMAIL);
        user.setPassword("$2a$10$hashed");
        return user;
    }

    /** 走一遍"发码"，把邮件里那个真正的 6 位码抓出来（验证码只能从邮件拿，不能从 Redis 反推）。 */
    private String sendAndCaptureCode() {
        given(userService.findByEmail(EMAIL)).willReturn(registeredUser());
        service.sendCode(EMAIL);
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        // atLeastOnce 而不是 times(1)：C2 会在同一个测试里连发 50 次码，
        // 用 times(1) 会在第 2 轮直接失败（那是断言写法的问题，不是被测逻辑的问题）。
        verify(emailService, atLeastOnce()).sendResetCodeEmail(eq(EMAIL), captor.capture());
        return captor.getValue();
    }

    private static String wrongCode(String right) {
        return "999999".equals(right) ? "999998" : "999999";
    }

    // ── ① 只存哈希 ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("C1 发码：Redis 里是 64 位 SHA-256(code+email)，不是 6 位明文")
    void sendStoresOnlyHash() {
        String code = sendAndCaptureCode();

        assertThat(code).matches("\\d{6}");
        String stored = store.get(K_CODE);
        assertThat(stored)
                .hasSize(64)
                .matches("[0-9a-f]{64}")
                // 同 email 一起哈希：单看 code 的哈希可以被预计算字典反查
                .isEqualTo(PasswordResetCodeService.sha256(code + KEY))
                .isNotEqualTo(code);
        assertThat(ttls.get(K_CODE)).isEqualTo(Duration.ofSeconds(300));
        assertThat(ttls.get(K_CD)).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    @DisplayName("C2 码空间：100000~999999，首位永远不是 0（不留前导零）")
    void codeHasNoLeadingZero() {
        for (int i = 0; i < 50; i++) {
            store.clear();
            ttls.clear();
            int value = Integer.parseInt(sendAndCaptureCode());
            assertThat(value).isBetween(100000, 999999);
        }
    }

    // ── ② 频控 ──────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("C3 60 秒内重复请求：只发一封、码不被覆盖（不报错）")
    void secondRequestWithin60sSendsNothing() {
        String first = sendAndCaptureCode();
        String hashAfterFirst = store.get(K_CODE);

        assertThatCode(() -> service.sendCode(EMAIL)).doesNotThrowAnyException();

        verify(emailService, times(1)).sendResetCodeEmail(anyString(), anyString());
        // 旧码必须原样保留：若被覆盖，用户手上那封邮件就作废了，且他不知道
        assertThat(store.get(K_CODE)).isEqualTo(hashAfterFirst);
        assertThat(first).matches("\\d{6}");
    }

    // ── ③ 防枚举：不存在 / 格式错 / 空 → 不查库、不写 Redis、不发信 ──────────────

    @Test
    @DisplayName("C4 邮箱未注册：返回成功，但 Redis 一个键都不写、一封都不发")
    void unknownEmailWritesNothing() {
        given(userService.findByEmail(EMAIL)).willReturn(null);

        assertThatCode(() -> service.sendCode(EMAIL)).doesNotThrowAnyException();

        assertThat(store).isEmpty();
        verifyNoInteractions(emailService);
    }

    @Test
    @DisplayName("C5 空值 / 坏格式：连库都不查（防枚举 + 省一次查询）")
    void blankOrMalformedEmailTouchesNothing() {
        for (String bad : new String[]{null, "", "   ", "not-an-email", "a@b"}) {
            assertThatCode(() -> service.sendCode(bad)).doesNotThrowAnyException();
        }
        assertThat(store).isEmpty();
        verifyNoInteractions(userService, emailService);
    }

    // ── ④ 发信失败：503 + 码回滚 ────────────────────────────────────────────────

    @Test
    @DisplayName("C6 发信失败：抛 503，且刚写的码/计数/频控占位全部删掉")
    void mailFailureRollsBackCode() {
        given(userService.findByEmail(EMAIL)).willReturn(registeredUser());
        willThrow(new BusinessException(com.smartrecruit.common.result.ResultCode.SERVICE_UNAVAILABLE,
                "验证码邮件发送失败，请稍后重试或联系管理员"))
                .given(emailService).sendResetCodeEmail(anyString(), anyString());

        assertThatThrownBy(() -> service.sendCode(EMAIL))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("验证码邮件发送失败");

        // 核心断言：不能留一个"用户永远不知道的码"
        assertThat(store).doesNotContainKeys(K_CODE, K_TRY, K_CD);
    }

    // ── ⑤ 校验成功 → 一次性票 ───────────────────────────────────────────────────

    @Test
    @DisplayName("C7 校验通过：发 32 位票（TTL 600s，值=userId），并立即作废码与计数")
    void verifyIssuesTicketAndConsumesCode() {
        String code = sendAndCaptureCode();
        store.put(K_TRY, "3");            // 之前错过 3 次也不影响本次成功

        String ticket = service.verifyCode(EMAIL, code);

        assertThat(ticket).hasSize(32).matches("[0-9a-f]{32}");
        assertThat(store.get(PasswordResetCodeService.KEY_TICKET + ticket)).isEqualTo(String.valueOf(USER_ID));
        assertThat(ttls.get(PasswordResetCodeService.KEY_TICKET + ticket)).isEqualTo(Duration.ofSeconds(600));
        assertThat(store).doesNotContainKeys(K_CODE, K_TRY);
    }

    @Test
    @DisplayName("C8 邮箱大小写不影响校验（键与哈希输入统一小写）")
    void verifyIsCaseInsensitive() {
        // 发码用原样邮箱（信要发到用户写的那个地址），校验时用户可能敲成大写 ——
        // 两条路都必须落到同一个 Redis 键、同一份哈希。
        String code = sendAndCaptureCode();
        given(userService.findByEmail("864435669@QQ.COM")).willReturn(registeredUser());

        String ticket = service.verifyCode("864435669@QQ.COM", code);

        assertThat(ticket).hasSize(32);
    }

    // ── ⑥ 校验失败：统一 400、计数 +1、超次后不再比对 ───────────────────────────

    @Test
    @DisplayName("C9 码错：400（文案与过期同句），计数 +1，码仍保留（还能再试）")
    void wrongCodeIncrementsAttempts() {
        String code = sendAndCaptureCode();

        assertThatThrownBy(() -> service.verifyCode(EMAIL, wrongCode(code)))
                .isInstanceOf(BusinessException.class)
                .hasMessage(PasswordResetCodeService.MSG_CODE_INVALID)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(400));

        assertThat(store.get(K_TRY)).isEqualTo("1");
        assertThat(store).containsKey(K_CODE);
        assertThat(ttls.get(K_TRY)).isEqualTo(Duration.ofSeconds(300));
    }

    @Test
    @DisplayName("C10 错满 5 次后：第 6 次连正确码也直接 400（不再比对）")
    void lockedAfterFiveWrongAttempts() {
        String code = sendAndCaptureCode();

        for (int i = 1; i <= 5; i++) {
            assertThatThrownBy(() -> service.verifyCode(EMAIL, wrongCode(code)))
                    .isInstanceOf(BusinessException.class);
        }
        assertThat(store.get(K_TRY)).isEqualTo("5");

        // 第 6 次拿**正确码**来 —— 仍然必须失败，且计数不再变化
        assertThatThrownBy(() -> service.verifyCode(EMAIL, code))
                .isInstanceOf(BusinessException.class)
                .hasMessage(PasswordResetCodeService.MSG_CODE_INVALID);
        assertThat(store.get(K_TRY)).isEqualTo("5");
        // 没有签出任何票
        assertThat(store.keySet()).noneMatch(k -> k.startsWith(PasswordResetCodeService.KEY_TICKET));
    }

    @Test
    @DisplayName("C11 码不存在（过期/从未发过）：400，文案与「码错」完全一样")
    void missingCodeIsIndistinguishable() {
        assertThatThrownBy(() -> service.verifyCode(EMAIL, "123456"))
                .isInstanceOf(BusinessException.class)
                .hasMessage(PasswordResetCodeService.MSG_CODE_INVALID);
        assertThat(store).isEmpty();
    }

    // ── ⑦ 用票改密码 ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("C12 票一次性：同一张票第二次用 → 400，且只改一次库")
    void ticketIsOneShot() {
        String ticket = service.verifyCode(EMAIL, sendAndCaptureCode());

        service.resetPasswordByTicket(ticket, "T174new!2026");

        assertThatThrownBy(() -> service.resetPasswordByTicket(ticket, "T174new!2026"))
                .isInstanceOf(BusinessException.class)
                .hasMessage(PasswordResetCodeService.MSG_TICKET_INVALID);
        verify(userMapper, times(1)).update(isNull(), any());
    }

    @Test
    @DisplayName("C13 密码太短：400 文案与 changepwd 同口径，且票**不被消费**（用户还能改长度重试）")
    void weakPasswordDoesNotConsumeTicket() {
        String ticket = service.verifyCode(EMAIL, sendAndCaptureCode());

        assertThatThrownBy(() -> service.resetPasswordByTicket(ticket, "12345"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("新密码长度不能少于 6 位");

        assertThat(store).containsKey(PasswordResetCodeService.KEY_TICKET + ticket);
        verify(userMapper, never()).update(isNull(), any());
    }

    @Test
    @DisplayName("C14 密码超 64 位：同上，票保留")
    void tooLongPasswordDoesNotConsumeTicket() {
        String ticket = service.verifyCode(EMAIL, sendAndCaptureCode());

        assertThatThrownBy(() -> service.resetPasswordByTicket(ticket, "a".repeat(65)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("新密码长度不能超过 64 位");

        assertThat(store).containsKey(PasswordResetCodeService.KEY_TICKET + ticket);
    }

    @Test
    @DisplayName("C15 票不存在 / 为空：400「验证链接已失效，请重新获取验证码」")
    void unknownTicketIsRejected() {
        assertThatThrownBy(() -> service.resetPasswordByTicket("deadbeefdeadbeefdeadbeefdeadbeef", "abcdef"))
                .isInstanceOf(BusinessException.class)
                .hasMessage(PasswordResetCodeService.MSG_TICKET_INVALID);
        assertThatThrownBy(() -> service.resetPasswordByTicket("  ", "abcdef"))
                .isInstanceOf(BusinessException.class)
                .hasMessage(PasswordResetCodeService.MSG_TICKET_INVALID);
        verifyNoInteractions(userMapper);
    }

    @Test
    @DisplayName("C16 票有效但用户已被删：UPDATE 0 行 → 报失效，不假装成功")
    void deletedUserIsReportedAsInvalidTicket() {
        String ticket = service.verifyCode(EMAIL, sendAndCaptureCode());
        given(userMapper.update(isNull(), any())).willReturn(0);

        assertThatThrownBy(() -> service.resetPasswordByTicket(ticket, "T174new!2026"))
                .isInstanceOf(BusinessException.class)
                .hasMessage(PasswordResetCodeService.MSG_TICKET_INVALID);
    }
}
