package com.smartrecruit.match.idempotency;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T222 ⑤：确认 token 的<b>固定向量</b>。
 *
 * <p>为什么要有固定向量：这套签名是<b>跨语言契约</b>（Java 签、Python 验），
 * 任何一边改了拼法（分隔符、字段顺序、userId 有没有进去、exp 是秒还是毫秒）
 * 都不会在本仓库里报错，只会表现为"采集端一律 403，用户点了确认也发不出去"。
 * 所以这里把 {@code userId|jobUrl|exp} 这条拼法的结果<b>钉死成常量</b> ——
 * 它由 Python 侧用同一套 {@code hmac.new(secret.encode(), signStr.encode(), sha256)}
 * 独立算出来过（见交付报告里的核对命令），不是从 Java 实现里抄的。
 *
 * <p>本单的关键变化：签名串从 {@code jobUrl|exp} 变成 {@code userId|jobUrl|exp}。
 * 若有人把 userId 漏掉/挪位置，下面这条断言会立刻变红。
 */
class ConfirmTokenServiceTest {

    /** 48 位十六进制的测试密钥；生产走环境变量 TSG_APPLY_TOKEN_SECRET。 */
    private static final String SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef";

    private static final Long USER_ID = 42L;
    private static final String JOB_URL = "https://www.zhipin.com/job_detail/abc.html";
    /** 2025-01-01T00:00:00Z，固定值只为让向量可复现。 */
    private static final long EXP = 1735689600L;

    /** signStr = "42|https://www.zhipin.com/job_detail/abc.html|1735689600" 的 HmacSHA256。 */
    private static final String EXPECTED_SIG =
            "744ece146dd018bbde2d40ab1fafe6aa5d5e65480a2231956b1f8e378984e23e";

    @Test
    @DisplayName("固定向量：token = exp.sig(userId|jobUrl|exp)，与 Python 侧独立算出的值逐字一致")
    void issuesContractVector() {
        ConfirmTokenService service = new ConfirmTokenService(SECRET);

        String token = service.issue(USER_ID, JOB_URL, EXP);

        assertThat(token).isEqualTo(EXP + "." + EXPECTED_SIG);
        // 形状：exp 是十进制秒，sig 是 64 位小写 hex（采集端按 '.' 切两段校验）
        String[] parts = token.split("\\.");
        assertThat(parts).hasSize(2);
        assertThat(parts[0]).isEqualTo(String.valueOf(EXP)).matches("\\d+");
        assertThat(parts[1]).matches("[0-9a-f]{64}");
    }

    @Test
    @DisplayName("userId 缺失 → 直接拒绝（绝不签一个'不知道替谁发'的 token）")
    void rejectsNullUserId() {
        ConfirmTokenService service = new ConfirmTokenService(SECRET);
        assertThatThrownBy(() -> service.issue(null, JOB_URL, EXP))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("userId");
    }

    @Test
    @DisplayName("没配密钥 → 明确失败，而不是签一个必被 403 的 token")
    void rejectsMissingSecret() {
        ConfirmTokenService service = new ConfirmTokenService("  ");
        assertThatThrownBy(() -> service.issue(USER_ID, JOB_URL, EXP))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(ConfirmTokenService.SECRET_ENV);
    }
}
