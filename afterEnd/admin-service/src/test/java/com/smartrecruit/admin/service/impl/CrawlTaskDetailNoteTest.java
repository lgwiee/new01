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
 */
class CrawlTaskDetailNoteTest {

    /** 事故现场的原样参数：15 条全部失败、一条 JD 都没有、错误码是采集端归一化的 UNKNOWN。 */
    private static final int INCIDENT_ATTEMPTED = 15;
    private static final int INCIDENT_FAILED = 15;
    private static final int INCIDENT_WITH_JD = 0;
    private static final String INCIDENT_CODE = "UNKNOWN";
    private static final String INCIDENT_MESSAGE = "详情未取到或正文过短（不足 80 字符）";

    @Test
    @DisplayName("事故现场：15 条 detail 全失败 → 必须给出非空备注，且写明条数与首个原因")
    void incidentMustLeaveTrace() {
        String note = CrawlTaskServiceImpl.detailFailureNote(true, true,
                INCIDENT_ATTEMPTED, INCIDENT_FAILED, INCIDENT_WITH_JD, INCIDENT_CODE, INCIDENT_MESSAGE);

        assertNotNull(note, "开了带 JD 且 15 条全失败，error_message 不许再是 NULL");
        // 文案三个要素：几条、全失败、首个原因。缺一个都答不上"为什么一条都没有"
        assertTrue(note.contains("15 条 detail 全部未取到 JD"), "要写清是 15 条全失败：" + note);
        assertTrue(note.contains("UNKNOWN"), "要带上首个原因的错误码：" + note);
        assertTrue(note.contains("正文"), "UNKNOWN 必须被翻译成『正文为空/过短』，不能原样甩给用户：" + note);
        assertTrue(note.startsWith("带 JD 采集失败"), "全失败与部分失败必须能一眼分开：" + note);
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
                        INCIDENT_ATTEMPTED, INCIDENT_FAILED, INCIDENT_WITH_JD, INCIDENT_CODE, INCIDENT_MESSAGE),
                "enabled=false 时必须与改造前逐字一致：不写备注");
    }

    @Test
    @DisplayName("部分失败：写备注但不判失败（11 条拿到 JD 的任务不该被标红）")
    void partialFailureLeavesTraceButStaysSuccess() {
        String note = CrawlTaskServiceImpl.detailFailureNote(true, true, 15, 4, 11, "HTTP_500", "详情接口返回 HTTP 500");

        assertNotNull(note);
        assertTrue(note.contains("4 条未取到 JD"), note);
        assertTrue(note.contains("新增带 JD 11 条"), note);
        assertTrue(note.startsWith("带 JD 采集不完整"), "部分失败不能写成『失败』：" + note);
        assertFalse(CrawlTaskServiceImpl.jdTotallyMissing(true, 15, 11), "有 11 条拿到 JD，不该判失败");
    }

    @Test
    @DisplayName("没开带 JD：不写备注（与 T108 之前的历史任务保持一致）")
    void withoutDetailNoNote() {
        assertNull(CrawlTaskServiceImpl.detailFailureNote(true, false, 0, 0, 0, null, null));
        assertNull(CrawlTaskServiceImpl.detailFailureNote(true, false, 15, 15, 0, "UNKNOWN", INCIDENT_MESSAGE));
    }

    @Test
    @DisplayName("一条 detail 都没发（全部无 security_id）：不判失败，也不冒领备注")
    void zeroAttemptNoNote() {
        assertNull(CrawlTaskServiceImpl.detailFailureNote(true, true, 0, 0, 0, null, null),
                "attempted=0 是数据源问题（无引用键），不是『取不到正文』，不许写成失败");
        assertFalse(CrawlTaskServiceImpl.jdTotallyMissing(true, 0, 0));
    }

    @Test
    @DisplayName("全成功：不写备注（不能给正常任务挂一条没用的说明）")
    void allSucceededNoNote() {
        assertNull(CrawlTaskServiceImpl.detailFailureNote(true, true, 15, 0, 15, null, null));
    }

    @Test
    @DisplayName("UNKNOWN 的语义补全：采集端不回具体码时，用户要看到『正文为空/过短』")
    void unknownIsExplained() {
        String reason = CrawlTaskServiceImpl.describeDetailReason("UNKNOWN", INCIDENT_MESSAGE);
        assertTrue(reason.startsWith("UNKNOWN（"), reason);
        assertTrue(reason.contains("正文为空/过短"), reason);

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
        String note = CrawlTaskServiceImpl.detailFailureNote(true, true, 15, 15, 0, "SOME_VERY_LONG_CODE", longMessage);
        assertNotNull(note);
        assertTrue(note.length() <= 481, "必须截断到 480 字以内，否则 MySQL 会拒写：" + note.length());
    }
}
