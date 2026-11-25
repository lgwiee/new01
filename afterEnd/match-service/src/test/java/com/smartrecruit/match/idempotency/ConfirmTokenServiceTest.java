package com.smartrecruit.match.idempotency;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConfirmTokenServiceTest {

    private static final String SECRET = "fixture-signing-key";
    private static final long EXP = 1700000300L;
    private static final String JOB_URL = "https://www.zhipin.com/job_detail/fixture.html";
    private static final String GREETING = "你好，我想了解这个岗位。";

    @Test
    void signsTheSameExactMessageAsThePythonVerifier() {
        ConfirmTokenService service = new ConfirmTokenService(SECRET);

        String token = service.issue(42L, JOB_URL, GREETING, EXP);

        assertThat(token)
                .isEqualTo("1700000300.e5167c37d2c103d16a25d97f10dfd4a435a2205e02a5468f29135e30e60bcc06");
        assertThat(service.issue(42L, JOB_URL, GREETING + " ", EXP)).isNotEqualTo(token);
        assertThat(service.issue(43L, JOB_URL, GREETING, EXP)).isNotEqualTo(token);
    }

    @Test
    void rejectsMissingUserOrMessage() {
        ConfirmTokenService service = new ConfirmTokenService(SECRET);
        assertThatThrownBy(() -> service.issue(null, JOB_URL, GREETING, EXP))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("userId");
        assertThatThrownBy(() -> service.issue(42L, JOB_URL, " ", EXP))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("文案");
    }

    @Test
    void rejectsMissingSecret() {
        ConfirmTokenService service = new ConfirmTokenService("  ");
        assertThatThrownBy(() -> service.issue(42L, JOB_URL, GREETING, EXP))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining(ConfirmTokenService.SECRET_ENV);
    }
}
