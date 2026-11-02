package com.smartrecruit.job.salary;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * T149：{@link SalaryParser} 的样例断言。
 *
 * <p>前半段是工单 §2 点名的 11 个样例（必须逐个断言），后半段是库内实际出现的写法
 * （2026-10-29 全表 517 个 distinct 值里挑出来的：小写 k、元/月、1000-1100元/天 等）
 * 与失败分支。数值一律用 {@code compareTo} 断言，避免 {@code 15} 与 {@code 15.00}
 * 因为 scale 不同被判不等。
 */
class SalaryParserTest {

    /** 断言：解析成功 + 单位换算后等于期望值 + 时间基正确。 */
    private static void assertParsed(String raw, String expectMinK, String expectMaxK,
                                     SalaryParser.Interval expectInterval) {
        SalaryParser.Result r = SalaryParser.analyze(raw);
        assertEquals(SalaryParser.Status.PARSED, r.status(), "状态应为 PARSED: " + raw);
        SalaryParser.Salary v = r.value();
        assertNotNull(v, "值不应为空: " + raw);
        assertEquals(0, new BigDecimal(expectMinK).compareTo(v.minK()),
                "下限不符: raw=" + raw + " 期望=" + expectMinK + " 实际=" + v.minK());
        assertEquals(0, new BigDecimal(expectMaxK).compareTo(v.maxK()),
                "上限不符: raw=" + raw + " 期望=" + expectMaxK + " 实际=" + v.maxK());
        assertEquals(expectInterval, v.interval(), "时间基不符: raw=" + raw);
    }

    // ==================== 工单 §2 的 11 个样例 ====================

    @Test
    @DisplayName("示例1：15-30K → 15/30 monthly（K 原值）")
    void sampleK() {
        assertParsed("15-30K", "15", "30", SalaryParser.Interval.MONTHLY);
    }

    @Test
    @DisplayName("示例2：15K-30K → 15/30 monthly（单位跟在每个数后面）")
    void sampleKSuffixEach() {
        assertParsed("15K-30K", "15", "30", SalaryParser.Interval.MONTHLY);
    }

    @Test
    @DisplayName("示例3：1-1.5万 → 10/15 monthly（万×10）")
    void sampleWan() {
        assertParsed("1-1.5万", "10", "15", SalaryParser.Interval.MONTHLY);
    }

    @Test
    @DisplayName("示例4：8000-12000元 → 8/12 monthly（元÷1000）")
    void sampleYuan() {
        assertParsed("8000-12000元", "8", "12", SalaryParser.Interval.MONTHLY);
    }

    @Test
    @DisplayName("示例5：8000-12000元/月 → 8/12 monthly（显式 /月 与不写等价）")
    void sampleYuanPerMonth() {
        assertParsed("8000-12000元/月", "8", "12", SalaryParser.Interval.MONTHLY);
    }

    @Test
    @DisplayName("示例6：200-300元/天 → 0.2/0.3 daily（不折算成月薪）")
    void samplePerDay() {
        assertParsed("200-300元/天", "0.2", "0.3", SalaryParser.Interval.DAILY);
    }

    @Test
    @DisplayName("示例7：50-80元/时 → 0.05/0.08 hourly（不折算成月薪）")
    void samplePerHour() {
        assertParsed("50-80元/时", "0.05", "0.08", SalaryParser.Interval.HOURLY);
    }

    @Test
    @DisplayName("示例8：年薪20-40万 → 200/400 yearly（万×10，不除以12）")
    void sampleYearly() {
        assertParsed("年薪20-40万", "200", "400", SalaryParser.Interval.YEARLY);
    }

    @Test
    @DisplayName("示例9：15-30K·14薪 → 15/30 monthly（先把·14薪剥掉，14 不能变成上限）")
    void sampleWanXin() {
        assertParsed("15-30K·14薪", "15", "30", SalaryParser.Interval.MONTHLY);
    }

    @Test
    @DisplayName("示例10：面议 → NEGOTIABLE，三列写 NULL（不写 0）")
    void sampleNegotiable() {
        SalaryParser.Result r = SalaryParser.analyze("面议");
        assertEquals(SalaryParser.Status.NEGOTIABLE, r.status());
        assertNull(r.value());
        assertNull(SalaryParser.parse("面议"));
    }

    @Test
    @DisplayName("示例11：空串 → NEGOTIABLE，三列写 NULL")
    void sampleEmpty() {
        assertEquals(SalaryParser.Status.NEGOTIABLE, SalaryParser.analyze("").status());
        assertEquals(SalaryParser.Status.NEGOTIABLE, SalaryParser.analyze("   ").status());
        assertNull(SalaryParser.parse(""));
    }

    // ==================== 库内实际写法（2026-10-29 全表 517 distinct 抽样） ====================

    @ParameterizedTest(name = "[{index}] {0} → {1}/{2} {3}")
    @DisplayName("库内真实取值：大小写 k、·N薪、元/月、日薪、时薪、单值")
    @CsvSource({
            // 小写 k（库里有 7 条 10-20k、6 条 15-22k 这种写法；LIKE '%K%' 靠 ci 排序规则能命中，
            // 这里靠 toLowerCase 之外的大小写无关判定）
            "10-20k,          10,     20,    MONTHLY",
            "20-40k·14薪,     20,     40,    MONTHLY",
            "30-50k,          30,     50,    MONTHLY",
            // 万 + 薪数装饰（连写、无间隔号，库里有 10 条 1-1.8万13薪）
            "1-1.8万13薪,     10,     18,    MONTHLY",
            "1.2-2.4万,       12,     24,    MONTHLY",
            // 元/月 显式写法（4 条）
            "7000-10000元/月, 7,      10,    MONTHLY",
            // 日薪：单值与四位数（1000-1100元/天 = 1.0-1.1K/天）
            "200元/天,        0.2,    0.2,   DAILY",
            "1000-1100元/天,  1,      1.1,   DAILY",
            // 时薪（T160：25×0.001 = 0.025，3 位正好装得下；旧口径 2 位被存成 0.03，误差 20%）
            "25元/时,         0.025,  0.025, HOURLY",
            // 无单位裸数字：按 K 处理（旧 REGEXP 分支的 ELSE 分支也是 NULL，这里更宽松，
            // 但库里没有这种值，不影响等价性 —— 见交付报告 §等价性）
            "15-30,           15,     30,    MONTHLY"
    })
    void realWorldSamples(String raw, String expectMinK, String expectMaxK,
                          SalaryParser.Interval expectInterval) {
        assertParsed(raw.trim(), expectMinK, expectMaxK, expectInterval);
    }

    // ==================== T160：时薪/日薪精度（DECIMAL(12,3)） ====================

    @Test
    @DisplayName("T160-1 15.5元/时 → 0.016（**四舍五入**，不是 0.015；0.02 的旧口径误差 29%）")
    void t160HourlyHalfYuan() {
        // 15.5 × 0.001 = 0.0155，3 位小数装不下最后一位 5 → HALF_UP 得 0.016。
        // 误差 = (0.016-0.0155)/0.0155 ≈ 3.2%（旧口径 0.02 的误差是 29%）。
        // 这里刻意写成 0.016 而不是 0.0155：列只有 3 位，写 0.0155 就是在断言一个库里存不下的值。
        assertParsed("15.5元/时", "0.016", "0.016", SalaryParser.Interval.HOURLY);
    }

    @Test
    @DisplayName("T160-2 200-350元/时 → 0.200 / 0.350（id=94 的真实原文）")
    void t160HourlyLarge() {
        assertParsed("200-350元/时", "0.200", "0.350", SalaryParser.Interval.HOURLY);
    }

    @Test
    @DisplayName("T160-3 150-200元/天 → 0.150 / 0.200（日薪同口径）")
    void t160Daily() {
        assertParsed("150-200元/天", "0.150", "0.200", SalaryParser.Interval.DAILY);
    }

    @Test
    @DisplayName("T160-4 1.5万/月 → 15.000（T149 的 CAST 丢小数回归，精度改了也必须钉住）")
    void t160WanKeepsDecimal() {
        // 这条是 T149 修过的 MySQL CAST(REGEXP_SUBSTR(...)) 丢小数 bug：曾被算成 1×10 = 10K。
        // T160 改精度时如果顺手动了乘法/取数顺序，就会在这里翻车 —— 所以单独钉一条。
        assertParsed("1.5万/月", "15", "15", SalaryParser.Interval.MONTHLY);
    }

    @ParameterizedTest(name = "[{index}] {0} → scale=3")
    @DisplayName("T160-5 所有解析结果的 BigDecimal scale 恒为 3（与列 DECIMAL(12,3) 对齐）")
    @ValueSource(strings = {"15-30K", "200-350元/时", "15.5元/时", "150-200元/天",
            "1.5万/月", "年薪20-40万", "25元/时", "15K"})
    void t160ScaleIsThree(String raw) {
        SalaryParser.Salary v = SalaryParser.parse(raw);
        assertNotNull(v, raw);
        assertEquals(3, v.minK().scale(), "下限 scale 应为 3: " + raw + " 实际=" + v.minK());
        assertEquals(3, v.maxK().scale(), "上限 scale 应为 3: " + raw + " 实际=" + v.maxK());
    }

    @Test
    @DisplayName("T160-6 精度提升不改变月薪档的数值（15-30K 仍是 15/30，不会变成 15.000/30.000 之外的东西）")
    void t160MonthlyValuesUnchanged() {
        // 用 compareTo 比"数值相等"，不依赖 scale —— 月薪档的边界判断只吃数值。
        assertParsed("15-30K", "15", "30", SalaryParser.Interval.MONTHLY);
        assertParsed("15-30K·14薪", "15", "30", SalaryParser.Interval.MONTHLY);
        assertParsed("8000-12000元", "8", "12", SalaryParser.Interval.MONTHLY);
        assertParsed("10-20k", "10", "20", SalaryParser.Interval.MONTHLY);
    }

    // ==================== 失败与边界 ====================

    @ParameterizedTest(name = "[{index}] 失败分支：{0}")
    @DisplayName("有数字但解析不出 → FAILED（写 NULL，但要打点）")
    @ValueSource(strings = {
            "30-15K",    // 区间倒挂（更可能是录入错误，不当成 15-30 猜）
            "0-0",       // 非正数：0 薪不是薪资，写进去会污染"5K以下"
    })
    void unparsableWithDigits(String raw) {
        SalaryParser.Result r = SalaryParser.analyze(raw);
        assertEquals(SalaryParser.Status.FAILED, r.status(), raw);
        assertNull(r.value());
    }

    @ParameterizedTest(name = "[{index}] 面议类写法：{0}")
    @DisplayName("无数字 → NEGOTIABLE（不是失败，不计告警）")
    @ValueSource(strings = {"薪资面议", "详谈", "--", "薪资保密"})
    void negotiableVariants(String raw) {
        assertEquals(SalaryParser.Status.NEGOTIABLE, SalaryParser.analyze(raw).status(), raw);
    }

    @Test
    @DisplayName("null → NEGOTIABLE，不抛异常（入库链路不能被一条空薪资打断）")
    void nullInput() {
        assertEquals(SalaryParser.Status.NEGOTIABLE, SalaryParser.analyze(null).status());
        assertNull(SalaryParser.parse(null));
    }

    @Test
    @DisplayName("全角数字 → 半角（采集端不保证，转换成本低于一次线上排错）")
    void fullWidthDigits() {
        assertParsed("１５-３０K", "15", "30", SalaryParser.Interval.MONTHLY);
    }

    @Test
    @DisplayName("单值区间：上下限相同（面议以外的单值写法不能丢）")
    void singleValue() {
        assertParsed("15K", "15", "15", SalaryParser.Interval.MONTHLY);
    }
}
