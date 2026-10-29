package com.smartrecruit.admin.service.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T154：带 JD 采集「detail 全失败」必须留痕。
 * T157：留痕时<b>原因必须来自采集端</b>（安全阀原文 / 首个岗位错误），而不是一路退到 UNKNOWN。
 *
 * <p>本用例的每一条都对着 2026-10-29 那次真实事故的一个字段写，不做泛化：
 * <pre>
 *   taskId=97  fetched=15 inserted=15 with_jd_count=0 error_message=NULL status=1
 *   日志：三批各「补到 JD 0 条，详情失败 5 条，无 security_id 0 条」
 * </pre>
 *
 * <p><b>为什么这组用例在改造前必红</b>：改造前 {@code enrichAndIngest} 里的
 * {@code detailFailed} 出了批次就丢掉，{@code runTask} 结尾只会走
 * {@code finish(SUCCESS, ..., null)} —— 没有任何一条路径能把"15 条全失败"变成非空的
 * {@code error_message}。所以只要断言"必须有备注"，改造前就不可能通过，
 * 这正是它作为回归闸门的价值（不是"补充覆盖"，是"钉死这次事故不许复发"）。
 *
 * <p><b>T157 为什么要写"完整字符串"而不是 {@code contains}</b>：
 * 优先级实现错了（比如 aborted 与首个 jd_error 谁先谁后写反），
 * {@code contains} 一条都抓不到 —— 两个原因都在串里，只是顺序错了。
 */
class CrawlTaskDetailNoteTest {

    /** 事故现场的原样参数：15 条全部失败、一条 JD 都没有、错误码是采集端归一化的 UNKNOWN。 */
    private static final int INCIDENT_ATTEMPTED = 15;
    private static final int INCIDENT_FAILED = 15;
    private static final int INCIDENT_WITH_JD = 0;
    private static final String INCIDENT_CODE = "UNKNOWN";
    private static final String INCIDENT_MESSAGE = "详情未取到或正文过短（不足 80 字符）";

    /** 采集端安全阀原文（T118 实测口径：风控码 + 已停止）。 */
    private static final String ABORTED_TEXT = "第 3 条详情返回 37（限流/风控/掉登录），已立即停止";

    /** UNKNOWN 的唯一合法解释（T157 更正后：空码是答案，不是"没给原因"）。 */
    private static final String UNKNOWN_REASON =
            "UNKNOWN（" + INCIDENT_MESSAGE + "；该码是采集端把空 error_code 归一化的结果，"
                    + "原义是『正文为空/过短』，不是『原因未知』）";

    @Test
    @DisplayName("事故现场：15 条 detail 全失败 → 必须给出非空备注，且写明条数与首个原因")
    void incidentMustLeaveTrace() {
        String note = CrawlTaskServiceImpl.detailFailureNote(true, true,
                INCIDENT_ATTEMPTED, INCIDENT_FAILED, INCIDENT_WITH_JD, null, INCIDENT_CODE, INCIDENT_MESSAGE);

        assertNotNull(note, "开了带 JD 且 15 条全失败，error_message 不许再是 NULL");
        // 文案三要素：条数、全失败、原因。缺一个都答不上"为什么一条都没有"
        assertEquals("带 JD 采集失败：detail attempted=15, ok=0, failed=15；采集端未给出原因：" + UNKNOWN_REASON,
                note);
    }

    // ==================== T157：原因的三级优先 ====================

    @Test
    @DisplayName("T157①：安全阀原因存在 → 用它（优先于首个岗位错误）")
    void abortedWinsOverJdError() {
        String note = CrawlTaskServiceImpl.detailFailureNote(true, true,
                15, 15, 0, ABORTED_TEXT, "HTTP_409", "详情接口返回 HTTP 409");

        assertEquals("带 JD 采集已中止：detail attempted=15, ok=0, failed=15；采集端原因：" + ABORTED_TEXT,
                note, "有安全阀原文时必须用它，不许被单条 jd_error 抢占");
        System.out.println("[T157① aborted 优先] " + note);
    }

    @Test
    @DisplayName("T157②：没有安全阀、有首个岗位错误 → 用 jd_error 原码")
    void jdErrorUsedWhenNoAbort() {
        String note = CrawlTaskServiceImpl.detailFailureNote(true, true,
                1, 1, 0, null, "HTTP_409", "详情接口返回 HTTP 409");

        assertEquals("带 JD 采集失败：detail attempted=1, ok=0, failed=1；首个岗位错误：HTTP_409（详情接口返回 HTTP 409）",
                note);
        System.out.println("[T157② jd_error] " + note);
    }

    @Test
    @DisplayName("T157③：两者都空 → 才退 UNKNOWN，且 UNKNOWN 要带正确解释（不是『原因未知』）")
    void unknownIsLastResort() {
        String note = CrawlTaskServiceImpl.detailFailureNote(true, true,
                1, 1, 0, null, null, null);

        assertEquals("带 JD 采集失败：detail attempted=1, ok=0, failed=1；采集端未给出原因："
                        + "UNKNOWN（采集端未给出说明；该码是采集端把空 error_code 归一化的结果，"
                        + "原义是『正文为空/过短』，不是『原因未知』）",
                note);
        System.out.println("[T157③ 退 UNKNOWN] " + note);
        assertFalse(note.contains("采集端对该情形不回具体错误码"),
                "T157：那句是错的 —— 采集端回得了（aborted / jd_error），是我们以前在 DTO 里丢了");
    }

    @Test
    @DisplayName("事故现场：判定为「一条 JD 都没拿到」→ 上层据此把任务标成失败")
    void incidentIsTotallyMissing() {
        assertTrue(CrawlTaskServiceImpl.jdTotallyMissing(true, INCIDENT_ATTEMPTED, INCIDENT_WITH_JD));
    }

    @Test
    @DisplayName("开关关闭：逐字恢复改造前行为（备注为 null、不判失败）")
    void switchOffRestoresLegacySilence() {
        assertNull(CrawlTaskServiceImpl.detailFailureNote(false, true,
                        INCIDENT_ATTEMPTED, INCIDENT_FAILED, INCIDENT_WITH_JD, ABORTED_TEXT,
                        INCIDENT_CODE, INCIDENT_MESSAGE),
                "enabled=false 时必须与改造前逐字一致：不写备注（安全阀原因也不例外）");
    }

    @Test
    @DisplayName("部分失败：写备注但不判失败（11 条拿到 JD 的任务不该被标红）")
    void partialFailureLeavesTraceButStaysSuccess() {
        String note = CrawlTaskServiceImpl.detailFailureNote(true, true,
                15, 4, 11, null, "HTTP_500", "详情接口返回 HTTP 500");

        assertEquals("带 JD 采集不完整：detail attempted=15, ok=11, failed=4；新增带 JD 11 条；"
                + "首个岗位错误：HTTP_500（详情接口返回 HTTP 500）", note);
        assertFalse(CrawlTaskServiceImpl.jdTotallyMissing(true, 15, 11), "有 11 条拿到 JD，不该判失败");
    }

    @Test
    @DisplayName("没开带 JD：不写备注（与 T108 之前的历史任务保持一致）")
    void withoutDetailNoNote() {
        assertNull(CrawlTaskServiceImpl.detailFailureNote(true, false, 0, 0, 0, null, null, null));
        assertNull(CrawlTaskServiceImpl.detailFailureNote(true, false, 15, 15, 0, null,
                "UNKNOWN", INCIDENT_MESSAGE));
    }

    @Test
    @DisplayName("一条 detail 都没发（全部无 security_id）：不判失败，也不冒领备注")
    void zeroAttemptNoNote() {
        assertNull(CrawlTaskServiceImpl.detailFailureNote(true, true, 0, 0, 0, null, null, null),
                "attempted=0 是数据源问题（无引用键），不是『取不到正文』，不许写成失败");
        assertFalse(CrawlTaskServiceImpl.jdTotallyMissing(true, 0, 0));
    }

    @Test
    @DisplayName("全成功：不写备注（不能给正常任务挂一条没用的说明）")
    void allSucceededNoNote() {
        assertNull(CrawlTaskServiceImpl.detailFailureNote(true, true, 15, 0, 15, null, null, null));
    }

    @Test
    @DisplayName("UNKNOWN 的语义补全：空码要翻译成『正文为空/过短』，且不再谎称采集端没回原因")
    void unknownIsExplained() {
        String reason = CrawlTaskServiceImpl.describeDetailReason("UNKNOWN", INCIDENT_MESSAGE);
        assertTrue(reason.startsWith("UNKNOWN（"), reason);
        assertTrue(reason.contains("正文为空/过短"), reason);
        assertFalse(reason.contains("不回具体错误码"), "T157：这句错话必须消失：" + reason);

        // 空码与 null 都按 UNKNOWN 处理 —— 采集端 "err or UNKNOWN" 的两种输入形态
        assertEquals(reason, CrawlTaskServiceImpl.describeDetailReason("", INCIDENT_MESSAGE));
        assertEquals(reason, CrawlTaskServiceImpl.describeDetailReason(null, INCIDENT_MESSAGE));

        // 有具体码时原样带上，别乱加后缀
        String plain = CrawlTaskServiceImpl.describeDetailReason("HTTP_409", "风控");
        assertEquals("HTTP_409（风控）", plain);
    }

    @Test
    @DisplayName("备注长度不超过 error_message 的 varchar(500)")
    void noteFitsColumn() {
        String longMessage = "很长的原因".repeat(200);
        String note = CrawlTaskServiceImpl.detailFailureNote(true, true,
                15, 15, 0, null, "SOME_VERY_LONG_CODE", longMessage);
        assertNotNull(note);
        assertTrue(note.length() <= 481, "必须截断到 480 字以内，否则 MySQL 会拒写：" + note.length());
        assertTrue(note.endsWith("…"), "截断要留可见痕迹：" + note.substring(note.length() - 10));
    }
}
