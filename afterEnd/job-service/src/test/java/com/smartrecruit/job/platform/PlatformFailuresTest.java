package com.smartrecruit.job.platform;

import com.smartrecruit.job.client.CollectorDetailException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T151 验收③之三：<b>失败两级语义</b>（整站失败 vs 单条跳过）。
 *
 * <h3>为什么这两级必须能被单独断言</h3>
 * "风控 → 停整批"这条规则的代价是不对称的：判错成"单条失败"会<b>继续往已封禁的账号发请求</b>
 * （账号停摆 30 分钟以上，全体用户买单）；判错成"整站失败"只是少跑一批（可重跑）。
 * 这种"代价不对称"的判定不能只写在注释里 —— 它得有一条用例钉住。
 *
 * <p>本类同时也把<b>现有口径</b>固定下来（含一个已知缺口：401 登录态失效目前算单条），
 * 免得后来的人以为是漏判而顺手改掉。
 */
class PlatformFailuresTest {

    @Test
    @DisplayName("F1 风控 409 / 限流 429 → 整站失败（必须停整批）")
    void riskControlIsWholeSite() {
        assertEquals(PlatformFailures.Level.WHOLE_SITE,
                PlatformFailures.classify(new IllegalStateException(
                        "采集失败：HTTP 409，账号已被 BOSS 风控（code 36）")));
        assertEquals(PlatformFailures.Level.WHOLE_SITE,
                PlatformFailures.classify(new IllegalStateException(
                        "采集失败：HTTP 429，猎聘返回限流/挑战页（RATE_LIMITED）")));
        // 采集端换文案但保留错误码，也要认
        assertEquals(PlatformFailures.Level.WHOLE_SITE,
                PlatformFailures.classify(new IllegalStateException("aborted=ACCOUNT_RISK")));
    }

    @Test
    @DisplayName("F2 岗位没了（NOT_FOUND）→ 单条跳过，不是整批失败")
    void jobGoneIsSingleItem() {
        CollectorDetailException gone = new CollectorDetailException(
                "详情未取到：NOT_FOUND：职位不存在或已下线", "NOT_FOUND", 404, "");
        assertEquals(PlatformFailures.Level.SINGLE_ITEM, PlatformFailures.classify(gone));
        assertTrue(PlatformFailures.isJobGone(gone));
    }

    @Test
    @DisplayName("F3 只有两种硬证据才够格改 job.status：404 或 job-expired 模板")
    void expiredEvidenceNeedsHardProof() {
        CollectorDetailException http404 = new CollectorDetailException(
                "详情未取到：NOT_FOUND：职位不存在或已下线", "NOT_FOUND", 404, "");
        assertTrue(PlatformFailures.isExpiredEvidence(http404));
        assertTrue(PlatformFailures.evidenceOf(http404).contains("404"));

        CollectorDetailException expiredTemplate = new CollectorDetailException(
                "详情未取到：NOT_FOUND：职位不存在或已下线", "NOT_FOUND", 200, "job-expired");
        assertTrue(PlatformFailures.isExpiredEvidence(expiredTemplate),
                "岗位下架但页面还在（200 + 过期模板）是这批死号的主体，必须认");
        assertTrue(PlatformFailures.evidenceOf(expiredTemplate).contains("job-expired"));

        // 200 + 空模板 = 采集端没说是哪种 → 不许动数据
        CollectorDetailException vague = new CollectorDetailException(
                "详情未取到：NOT_FOUND：职位不存在或已下线", "NOT_FOUND", 200, "");
        assertFalse(PlatformFailures.isExpiredEvidence(vague));

        // 裸异常（证据在包装里丢了）→ 不许动数据
        assertFalse(PlatformFailures.isExpiredEvidence(new IllegalStateException("NOT_FOUND")));
        // 非 NOT_FOUND 的失败 → 不许动数据
        assertFalse(PlatformFailures.isExpiredEvidence(
                new CollectorDetailException("详情未取到：TIMEOUT", "TIMEOUT", 500, "")));
    }

    @Test
    @DisplayName("F4 注册表查不到平台 → 整站失败（不是「这一条不行」）")
    void missingScraperIsWholeSite() {
        PlatformFailures.PlatformUnavailableException error =
                new PlatformFailures.PlatformUnavailableException("fake2", "没有注册 fake2 平台的 scraper");
        assertEquals(PlatformFailures.Level.WHOLE_SITE, PlatformFailures.classify(error));
        assertFalse(PlatformFailures.isJobGone(error), "平台没有 ≠ 岗位没了，不能记 notFound");
        assertFalse(PlatformFailures.isExpiredEvidence(error), "更不能据此下架岗位");
    }

    @Test
    @DisplayName("F5 未知错误 / 正文太短 → 单条跳过（一条坏数据不废掉一批采集）")
    void unknownErrorIsSingleItem() {
        assertEquals(PlatformFailures.Level.SINGLE_ITEM,
                PlatformFailures.classify(new IllegalArgumentException("列表未返回 security_id")));
        assertEquals(PlatformFailures.Level.SINGLE_ITEM,
                PlatformFailures.classify(new IllegalStateException("采集端这条没给出合格正文（12 字符）")));
        assertEquals(PlatformFailures.Level.SINGLE_ITEM, PlatformFailures.classify(null));
    }

    @Test
    @DisplayName("F6 已知缺口：401 登录态失效目前算单条（钉住现状，改它要单独立单）")
    void loginExpiredIsStillSingleItemForNow() {
        IllegalStateException auth = new IllegalStateException(
                "采集失败：HTTP 401，采集端登录态失效，请在采集端执行 boss login --cookie-source edge 重新登录");
        assertEquals(PlatformFailures.Level.SINGLE_ITEM, PlatformFailures.classify(auth),
                "如果哪天把 401 改成整站失败，必须同时改这条用例并说明行为变化");
    }
}
