package com.smartrecruit.match.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T229：BOSS 职位链接的归一化与平台岗位 ID 抽取。
 *
 * <p>ID 抽取的向量取自 T116 当时在真库上验过的样本
 * （{@code SourceJobIdExtractor} 类注释里记的那几条），以及本单 id=21 / id=5 两条真实链接 ——
 * 两边必须是同一条规则，否则"队列按链接判重"与"job 表按平台 ID 判重"会对不上。
 */
class BossPostingsTest {

    @ParameterizedTest
    @CsvSource({
            // 真实链接 → 平台岗位 ID（含 _ 、- 、~ 三类 base62 符号）
            "https://www.zhipin.com/job_detail/db2c36086450a93c0nxy0tq8EFpY.html, db2c36086450a93c0nxy0tq8EFpY",
            "https://www.zhipin.com/job_detail/eb6001abfc2e64c00nx529W0F1ZT.html, eb6001abfc2e64c00nx529W0F1ZT",
            "https://www.zhipin.com/job_detail/3dc16accf051334203N_39-5FVtW.html, 3dc16accf051334203N_39-5FVtW",
            "https://www.zhipin.com/job_detail/8c64f66ff35537861XR529S7FFU~.html, 8c64f66ff35537861XR529S7FFU~",
            "https://www.zhipin.com/job_detail/89e17adbf5f5281d0nF82tm_ElFS.html, 89e17adbf5f5281d0nF82tm_ElFS"
    })
    @DisplayName("真实链接：归一化不变、平台岗位 ID 抽得出来")
    void extractsSourceJobIdFromRealLinks(String url, String expectedId) {
        String posting = BossPostings.normalize(url);

        assertThat(posting).isEqualTo(url);
        assertThat(BossPostings.sourceJobId(posting)).isEqualTo(expectedId);
    }

    @Test
    @DisplayName("带追踪参数 / 锚点 / 首尾空白 → 归一化成规范形（与队列表的去重键同一个写法）")
    void stripsQueryFragmentAndWhitespace() {
        String posting = BossPostings.normalize(
                "  https://www.zhipin.com/job_detail/db2c36086450a93c0nxy0tq8EFpY.html?ka=search_list_1#detail ");

        assertThat(posting).isEqualTo("https://www.zhipin.com/job_detail/db2c36086450a93c0nxy0tq8EFpY.html");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://www.zhipin.com/job_detail/db2c36086450a93c0nxy0tq8EFpY.html",   // 必须 https
            "https://zhipin.com/job_detail/db2c36086450a93c0nxy0tq8EFpY.html",       // 必须带 www
            "https://www.zhipin.com.job_detail/db2c36086450a93c0nxy0tq8EFpY.html",  // 不是域名
            "https://evil.example.com/job_detail/db2c36086450a93c0nxy0tq8EFpY.html",
            "https://www.zhipin.com/job_detail/db2c36086450a93c0nxy0tq8EFpY",      // 缺 .html
            "https://www.zhipin.com/job_detail/db2c36086450a93c0nxy0tq8EFpY.htm",
            "synthetic:0f0f0f0f-0000-0000-0000-000000000000",
            "not a url"
    })
    @DisplayName("不是可识别的 BOSS 职位链接 → null")
    void rejectsNonBossLinks(String link) {
        assertThat(BossPostings.normalize(link)).isNull();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void blankIsNotALink(String link) {
        assertThat(BossPostings.normalize(link)).isNull();
        assertThat(BossPostings.sourceJobId(null)).isNull();
    }

    @Test
    @DisplayName("ID 太短（通用页名 index / abc）→ 抽不出，判重退回链接（T116 同口径）")
    void tooShortIdYieldsNull() {
        String posting = BossPostings.normalize("https://www.zhipin.com/job_detail/abc.html");

        assertThat(posting).isNotNull();
        assertThat(BossPostings.sourceJobId(posting)).isNull();
    }

    @Test
    @DisplayName("ID 超过列宽 64 → 抽不出，而不是截断后硬塞（截断的键会把不同岗位合成一个）")
    void tooLongIdYieldsNull() {
        String posting = BossPostings.normalize(
                "https://www.zhipin.com/job_detail/" + "a".repeat(65) + ".html");

        assertThat(posting).isNotNull();
        assertThat(BossPostings.sourceJobId(posting)).isNull();
    }

    @Test
    @DisplayName("正好 64 位是上界（含）")
    void sixtyFourIsAccepted() {
        String posting = BossPostings.normalize(
                "https://www.zhipin.com/job_detail/" + "a".repeat(64) + ".html");

        assertThat(BossPostings.sourceJobId(posting)).hasSize(64);
    }
}
