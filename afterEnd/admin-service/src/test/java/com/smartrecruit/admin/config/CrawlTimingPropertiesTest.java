package com.smartrecruit.admin.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * T115：读超时公式的边界（不依赖 Spring，纯函数）。
 *
 * <p>这一组断言就是工单第 1 条的"账"：改造前恒 180s，而 15 条详情要 225–375s。
 * 现在公式必须保证 count=15 时超时 &gt; 375s，且不能无限大。
 */
class CrawlTimingPropertiesTest {

    private static CrawlTimingProperties defaults() {
        // (base=180, detailDelayMin=15, detailDelayMax=25, batchSize=5) —— 与实际 application.yaml 一致
        return new CrawlTimingProperties(180, 15, 25, 5);
    }

    @Test
    @DisplayName("不带详情：超时保持 180s，与改造前完全一致")
    void withoutDetailKeepsLegacyTimeout() {
        CrawlTimingProperties timing = defaults();
        assertEquals(180, timing.readTimeoutSeconds(15, false));
        assertEquals(180, timing.readTimeoutSeconds(100, false));
        assertEquals(180, timing.readTimeoutSeconds(1, false));
    }

    @Test
    @DisplayName("带详情 count=5：60 + 5×(25+5) = 210s（单批不会被超时打死）")
    void withDetailBatchOfFive() {
        assertEquals(210, defaults().readTimeoutSeconds(5, true));
    }

    @Test
    @DisplayName("带详情 count=15：510s > 最坏耗时 375s（id=73 的病根在这里）")
    void withDetailFifteenExceedsWorstCase() {
        int timeout = defaults().readTimeoutSeconds(15, true);
        assertEquals(510, timeout);
        // 采集端 15 条详情的最坏耗时 15×25=375s，必须留出余量，否则又是一次必然超时
        org.junit.jupiter.api.Assertions.assertTrue(timeout > 375,
                "count=15 的读超时必须大于 375s（15×25s），实际 " + timeout);
    }

    @Test
    @DisplayName("上限 900s：count=30 算出 960 也必须被截住")
    void cappedAt900() {
        assertEquals(900, defaults().readTimeoutSeconds(30, true));
        assertEquals(900, defaults().readTimeoutSeconds(100, true));
    }

    @Test
    @DisplayName("count<=0 按 1 条算，不产生小于固定开销的超时")
    void nonPositiveCountTreatedAsOne() {
        assertEquals(90, defaults().readTimeoutSeconds(0, true));
        assertEquals(90, defaults().readTimeoutSeconds(-5, true));
        assertEquals(90, defaults().readTimeoutSeconds(1, true));
    }

    @Test
    @DisplayName("配置写坏（0/负数）时回落到默认值，而不是算出 0 秒超时")
    void invalidConfigFallsBackToDefaults() {
        CrawlTimingProperties broken = new CrawlTimingProperties(0, 0, -1, 0);
        assertEquals(180, broken.getBaseTimeoutSeconds());
        assertEquals(15, broken.getDetailDelayMinSeconds());
        assertEquals(25, broken.getDetailDelayMaxSeconds());
        assertEquals(5, broken.getDetailBatchSize());
        assertEquals(210, broken.readTimeoutSeconds(5, true));
    }

    @Test
    @DisplayName("delayMax 从配置读：配置成 40 时公式同步放大")
    void delayMaxComesFromConfig() {
        CrawlTimingProperties slow = new CrawlTimingProperties(180, 30, 40, 5);
        // 60 + 5×(40+5) = 285
        assertEquals(285, slow.readTimeoutSeconds(5, true));
    }
}
