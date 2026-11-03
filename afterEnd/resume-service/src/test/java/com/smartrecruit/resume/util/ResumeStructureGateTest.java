package com.smartrecruit.resume.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T167 结构门单测。
 *
 * <p>这一组断言的"账"是：<b>拒掉的 4 份非简历，一条 AI 调用都不会发生</b>。
 * 结构门是纯函数，所以这里不需要 Spring、不需要 mock，直接把夹具正文喂进去，
 * 逐条核对"哪一条没满足"。
 *
 * <p>夹具在 {@code src/test/resources/fixtures/t167/}，共 6 份：
 * 真简历 ×2（含应届生）、合同、报价单、论文、只有手机号的便签。
 */
class ResumeStructureGateTest {

    /** 线上默认阈值，与 application.yaml / ResumeParseProperties 一致。 */
    private static final int MIN_CHARS = 200;
    private static final int MIN_SECTIONS = 3;

    private static String fixture(String name) throws Exception {
        try (InputStream in = ResumeStructureGateTest.class
                .getResourceAsStream("/fixtures/t167/" + name)) {
            assertNotNull(in, "夹具缺失：/fixtures/t167/" + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static ResumeStructureGate.Result judge(String text) {
        return ResumeStructureGate.evaluate(text, MIN_CHARS, MIN_SECTIONS);
    }

    // ==================== 应该通过：真简历 ====================

    @ParameterizedTest(name = "真简历应通过：{0}")
    @ValueSource(strings = {"real-resume-java-backend.txt", "real-resume-fresh-graduate.txt"})
    @DisplayName("真简历（含应届生）四条全满足，结构门放行")
    void realResumePasses(String file) throws Exception {
        ResumeStructureGate.Result r = judge(fixture(file));
        assertTrue(r.resume(), file + " 被结构门误杀了，缺项=" + r.missingText()
                + "，字数=" + r.compactChars() + "，段落=" + r.sectionNames());
        // 四项必须逐条落实，不能靠"碰巧没进 missing"
        assertEquals(0, r.missing().size(), "通过时 missing 必须为空");
        assertTrue(r.identityHit(), "真简历必须有身份线索");
        assertTrue(r.experienceHit(), "真简历必须有经历线索");
        assertTrue(r.sectionHits() >= MIN_SECTIONS, "真简历至少命中 3 类段落，实际 " + r.sectionHits());
        assertTrue(r.compactChars() >= MIN_CHARS, "真简历字数应 ≥" + MIN_CHARS);
    }

    @Test
    @DisplayName("应届生没有工作经历 → 靠「教育」单条就满足经历线索，不许误杀")
    void educationAloneCountsAsExperience() {
        // 这份正文刻意不含「工作经历/项目经验/实习」任何一个词 —— 只有教育背景。
        // 应届生简历就是这个样子，工单的硬约束要求它必须能过经历线索。
        String text = """
                陈晨
                电话：13500001111
                求职意向：测试工程师
                教育背景
                2023.09-2026.06  长沙民政职业技术学院  软件技术  大专
                主修课程：软件测试基础、Java 基础、数据库应用
                专业技能
                熟悉黑盒测试用例设计，会写缺陷单，了解 Postman 做接口调试
                自我评价
                细心，能坐得住，愿意从重复的手工测试做起
                """;
        ResumeStructureGate.Result r = judge(text);
        assertTrue(r.experienceHit(), "只有教育经历也必须算经历线索");
        assertFalse(r.missing().contains(ResumeStructureGate.MISSING_NO_EXPERIENCE),
                "应届生不该因为没写工作经历被拒，缺项=" + r.missingText());
        assertTrue(r.sectionHits() >= 3, "段落命中=" + r.sectionNames());
    }

    // ==================== 应该拒绝：像简历但不是 ====================

    @Test
    @DisplayName("劳动合同：有姓名/电话/公司名 + 有「工作内容」，仍必须拒")
    void contractRejected() throws Exception {
        ResumeStructureGate.Result r = judge(fixture("contract-labor.txt"));
        assertFalse(r.resume(), "劳动合同被放行了");
        // 这份合同恰好命中「工作内容」，所以经历线索是 true —— 真正拦住它的是段落类别数。
        // 这条断言就是"为什么老逻辑会漏"的证据：只查"有没有简历要素"，它全都有。
        assertTrue(r.identityHit(), "合同里本来就有姓名和电话");
        assertTrue(r.experienceHit(), "合同里有「工作内容」，经历线索也会命中");
        assertTrue(r.compactChars() >= MIN_CHARS, "合同正文够长，字数门拦不住它");
        assertEquals(java.util.List.of(ResumeStructureGate.MISSING_FEW_SECTIONS), r.missing(),
                "只该因段落类别不足被拒，实际缺项=" + r.missingText());
        assertTrue(r.reasonText().contains("简历段落"), "原因要说清是段落不够：" + r.reasonText());
    }

    @Test
    @DisplayName("报价单：公司名 + 两个手机号 + 邮箱 + 金额，仍必须拒")
    void quotationRejected() throws Exception {
        ResumeStructureGate.Result r = judge(fixture("quotation-smt.txt"));
        assertFalse(r.resume(), "报价单被放行了");
        assertTrue(r.identityHit(), "报价单上有电话和邮箱");
        assertFalse(r.experienceHit(), "报价单没有教育/工作/项目段落");
        assertTrue(r.missing().contains(ResumeStructureGate.MISSING_NO_EXPERIENCE));
        assertTrue(r.missing().contains(ResumeStructureGate.MISSING_FEW_SECTIONS));
    }

    @Test
    @DisplayName("论文：长文本 + 邮箱 + 「硕士学位论文」，仍必须拒")
    void paperRejected() throws Exception {
        ResumeStructureGate.Result r = judge(fixture("paper-thesis-abstract.txt"));
        assertFalse(r.resume(), "论文被放行了");
        assertTrue(r.compactChars() > MIN_CHARS * 3, "论文比任何简历都长，字数门不可能拦住它");
        assertTrue(r.identityHit(), "论文有通信作者邮箱");
        // 「硕士学位论文」会命中教育类词 —— 所以它一定拿到经历线索，只能靠段落类别数拒
        assertEquals(java.util.List.of(ResumeStructureGate.MISSING_FEW_SECTIONS), r.missing(),
                "实际缺项=" + r.missingText());
    }

    @Test
    @DisplayName("只有手机号的便签：字数不够 + 没有经历，必须拒")
    void phoneOnlyNoteRejected() throws Exception {
        ResumeStructureGate.Result r = judge(fixture("note-phone-only.txt"));
        assertFalse(r.resume(), "便签被放行了");
        assertTrue(r.identityHit(), "便签上确实有手机号 —— 这也是老逻辑会放行它的原因");
        assertTrue(r.missing().contains(ResumeStructureGate.MISSING_TOO_SHORT),
                "缺项=" + r.missingText());
        assertTrue(r.missing().contains(ResumeStructureGate.MISSING_NO_EXPERIENCE));
        assertTrue(r.reasonText().contains("正文太短"), r.reasonText());
    }

    @Test
    @DisplayName("段落与字数都够、但没有手机/邮箱/姓名标签 → 缺身份线索")
    void missingIdentityRejected() {
        String text = """
                教育背景
                2019.09-2023.06  某某大学  计算机科学与技术  本科
                主修课程：数据结构、操作系统、计算机网络、数据库原理、编译原理
                在校期间获得校级一等奖学金两次，担任班级学习委员，组织过三次技术分享活动
                工作经历
                2023.07-2025.01  某某科技有限公司  Java 开发工程师
                负责订单模块的接口开发与线上问题排查，独立完成了订单导出功能的性能优化，
                把批量导出接口的响应时间从 6 秒降到 800 毫秒，期间补充了 40 多个单元测试
                专业技能
                熟悉 Java、Spring Boot、MySQL，了解 Redis 与消息队列的基本用法
                自我评价
                踏实，能扛压，遇到问题先看日志再问人，愿意长期在后台开发方向深耕
                """;
        ResumeStructureGate.Result r = judge(text);
        assertFalse(r.resume());
        assertEquals(java.util.List.of(ResumeStructureGate.MISSING_NO_IDENTITY), r.missing(),
                "实际缺项=" + r.missingText() + "，字数=" + r.compactChars());
    }

    @Test
    @DisplayName("空正文：不抛异常，直接判非简历")
    void blankTextRejected() {
        assertFalse(ResumeStructureGate.evaluate(null, MIN_CHARS, MIN_SECTIONS).resume());
        ResumeStructureGate.Result r = ResumeStructureGate.evaluate("   \n\t ", MIN_CHARS, MIN_SECTIONS);
        assertFalse(r.resume());
        assertEquals(0, r.compactChars());
        assertTrue(r.missing().contains(ResumeStructureGate.MISSING_TOO_SHORT));
    }

    // ==================== 细节：手机号写法 / 阈值可配 ====================

    @Test
    @DisplayName("138 0013 8000 / 138-0013-8000 这种带分隔符的手机号也要认出来")
    void phoneWithSeparatorsRecognized() {
        String base = """
                教育背景   2019.09-2023.06 某某大学 本科
                工作经历   2023.07-至今 某某公司 Java 开发
                专业技能   熟悉 Java
                自我评价   踏实
                """;
        assertTrue(judge(base.replace("教育背景", "教育背景 电话：138 0013 8000")).identityHit());
        assertTrue(judge(base.replace("教育背景", "教育背景 电话：138-0013-8000")).identityHit());
        assertFalse(judge(base).identityHit(), "没有任何联系方式时不能凭空认为有身份线索");
    }

    @Test
    @DisplayName("阈值可配：同一份短简历 minChars=20 时通过，默认 200 时被字数拦")
    void thresholdsAreConfigurable() {
        String shortResume = """
                王小明  13800138000
                教育背景  某某学院 大专 2023.09-2026.06
                专业技能  熟悉 Java 基础
                自我评价  认真
                """;
        ResumeStructureGate.Result strict = ResumeStructureGate.evaluate(shortResume, 200, 3);
        assertFalse(strict.resume());
        assertEquals(java.util.List.of(ResumeStructureGate.MISSING_TOO_SHORT), strict.missing(),
                "实际缺项=" + strict.missingText());

        ResumeStructureGate.Result loose = ResumeStructureGate.evaluate(shortResume, 20, 3);
        assertTrue(loose.resume(), "放宽 minChars 后应当通过，缺项=" + loose.missingText());
    }

    @Test
    @DisplayName("minSectionHits 可配：把门槛从实际命中数往上抬一档，同一份真简历即被拒")
    void higherSectionFloorIsStricter() throws Exception {
        String text = fixture("real-resume-java-backend.txt");
        int hits = judge(text).sectionHits();
        assertTrue(hits >= 3, "夹具段落命中 " + hits + " 类");
        assertTrue(ResumeStructureGate.evaluate(text, MIN_CHARS, hits).resume(),
                "门槛等于命中数时应通过");
        assertFalse(ResumeStructureGate.evaluate(text, MIN_CHARS, hits + 1).resume(),
                "门槛抬到 " + (hits + 1) + " 时应被拒");
    }

    @Test
    @DisplayName("原因文案逐条列出缺哪一项，不许只说「没有识别到」")
    void reasonTextIsSpecific() throws Exception {
        String reason = judge(fixture("note-phone-only.txt")).reasonText();
        assertTrue(reason.contains("正文太短"), reason);
        assertTrue(reason.contains("经历线索"), reason);
        assertTrue(reason.contains("简历段落"), reason);
        assertFalse(reason.contains("TOO_SHORT"), "面向用户的文案不该出现内部码：" + reason);
    }
}
