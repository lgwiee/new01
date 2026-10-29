package com.smartrecruit.job.ingest;

import com.smartrecruit.job.dto.BossJobItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T148-P1② 单测：每个字段各一个"合法/非法"用例 + 整批混 3 条脏数据只丢那 3 条。
 * 纯 Mockito-free 单测，不依赖 Spring / DB。
 */
class IngestGuardTest {

    private final IngestGuard guard = new IngestGuard(new IngestGuardProperties());

    private BossJobItem valid() {
        BossJobItem it = new BossJobItem();
        it.setJobId("abc123XYZ");
        it.setSourceUrl("https://www.zhipin.com/job_detail/abc.html");
        it.setTitle("Java 工程师");
        it.setCompany("某科技公司");
        it.setCity("长沙");
        it.setSalary("15-30K");
        it.setDescription("这是一段正常的 JD 正文，长度足够短。");
        it.setSource("boss");
        return it;
    }

    // ── source_job_id ──
    @Test
    @DisplayName("source_job_id 合法 → 通过（validate 返回 null）")
    void sourceJobIdValid() {
        assertEquals(null, guard.validate(valid()));
    }

    @Test
    @DisplayName("source_job_id 含非法字符(如 '/') → 拒绝 BAD_SOURCE_JOB_ID")
    void sourceJobIdInvalidChar() {
        BossJobItem it = valid();
        it.setJobId("abc/123");
        assertEquals(IngestGuard.RejectReason.BAD_SOURCE_JOB_ID, guard.validate(it));
    }

    @Test
    @DisplayName("source_job_id 超长(>160) → 拒绝 BAD_SOURCE_JOB_ID")
    void sourceJobIdTooLong() {
        BossJobItem it = valid();
        it.setJobId("a".repeat(161));
        assertEquals(IngestGuard.RejectReason.BAD_SOURCE_JOB_ID, guard.validate(it));
    }

    // ── source_url ──
    @Test
    @DisplayName("source_url 合法 http(s)+白名单 host → 通过")
    void sourceUrlValid() {
        assertEquals(null, guard.validate(valid()));
    }

    @Test
    @DisplayName("source_url 非 http(s) 协议 → 拒绝 BAD_SOURCE_URL_SCHEME")
    void sourceUrlBadScheme() {
        BossJobItem it = valid();
        it.setSourceUrl("ftp://www.zhipin.com/x");
        assertEquals(IngestGuard.RejectReason.BAD_SOURCE_URL_SCHEME, guard.validate(it));
    }

    @Test
    @DisplayName("source_url host 不在白名单 → 拒绝 BAD_SOURCE_URL_HOST")
    void sourceUrlBadHost() {
        BossJobItem it = valid();
        it.setSourceUrl("https://evil.example.com/x");
        assertEquals(IngestGuard.RejectReason.BAD_SOURCE_URL_HOST, guard.validate(it));
    }

    @Test
    @DisplayName("source_url 缺失 → 拒绝 MISSING_SOURCE_URL")
    void sourceUrlMissing() {
        BossJobItem it = valid();
        it.setSourceUrl(null);
        assertEquals(IngestGuard.RejectReason.MISSING_SOURCE_URL, guard.validate(it));
    }

    // ── jd_text 上界 ──
    @Test
    @DisplayName("jd_text 超 200KB → 拒绝 JD_TOO_LONG")
    void jdTooLong() {
        BossJobItem it = valid();
        it.setDescription("x".repeat(200_001));
        assertEquals(IngestGuard.RejectReason.JD_TOO_LONG, guard.validate(it));
    }

    // ── 必填缺失 ──
    @Test
    @DisplayName("title 缺失/空白 → 拒绝 MISSING_TITLE")
    void titleMissing() {
        BossJobItem it = valid();
        it.setTitle("   ");
        assertEquals(IngestGuard.RejectReason.MISSING_TITLE, guard.validate(it));
    }

    @Test
    @DisplayName("source_job_id 缺失 → 拒绝 MISSING_SOURCE_JOB_ID")
    void jobIdMissing() {
        BossJobItem it = valid();
        it.setJobId(null);
        assertEquals(IngestGuard.RejectReason.MISSING_SOURCE_JOB_ID, guard.validate(it));
    }

    // ── 清洗（保留该条，不拒绝）──
    @Test
    @DisplayName("title 超长 → 不拒绝，normalize 后截断到 200")
    void titleTooLongTruncated() {
        BossJobItem it = valid();
        it.setTitle("T".repeat(300));
        assertEquals(null, guard.validate(it), "超长 title 不应被拒");
        guard.filter(List.of(it));
        assertEquals(200, it.getTitle().length());
    }

    @Test
    @DisplayName("salary 越界(99999K) → 不拒绝，normalize 后置空（不写脏值）")
    void salaryOutOfRangeNulled() {
        BossJobItem it = valid();
        it.setSalary("99999K");
        assertEquals(null, guard.validate(it), "薪资越界不应被拒（只置空）");
        guard.filter(List.of(it));
        assertNull(it.getSalary(), "越界薪资应被置空，不写脏值");
    }

    @Test
    @DisplayName("title 含控制字符 → normalize 后剥离")
    void controlCharsStripped() {
        BossJobItem it = valid();
        it.setTitle("A\u0001B\u007FC");
        guard.filter(List.of(it));
        assertEquals("ABC", it.getTitle());
    }

    // ── 整批混 3 条脏数据 → 只丢那 3 条 ──
    @Test
    @DisplayName("整批 5 条混 3 条脏（缺 title / 坏 host / JD 超长）→ 只丢 3 条，accept 2 条")
    void batchDropsOnlyDirty() {
        BossJobItem clean1 = valid();
        BossJobItem clean2 = valid();
        clean2.setJobId("boss222");
        clean2.setSourceUrl("https://www.liepin.com/job/222.shtml");
        clean2.setTitle("测试工程师");

        BossJobItem dirtyTitle = valid();
        dirtyTitle.setTitle("");
        BossJobItem dirtyUrl = valid();
        dirtyUrl.setSourceUrl("https://evil.com/x");
        BossJobItem dirtyJd = valid();
        dirtyJd.setDescription("x".repeat(200_001));

        List<BossJobItem> batch = new ArrayList<>(List.of(clean1, dirtyTitle, clean2, dirtyUrl, dirtyJd));
        IngestGuardResult r = guard.filter(batch);
        assertEquals(5, r.getReceived());
        assertEquals(2, r.getAccepted());
        assertEquals(3, r.getRejected());
        assertEquals(2, r.getAcceptedItems().size());
        assertEquals(3, r.getRejectedByReason().values().stream().mapToInt(Integer::intValue).sum());
    }

    // ── 配置关闭 → 全放行 ──
    @Test
    @DisplayName("enabled=false → 整批原样放行（received=accepted，且 acceptedItems 回填）")
    void disabledPassthrough() {
        IngestGuardProperties p = new IngestGuardProperties();
        p.setEnabled(false);
        IngestGuard g = new IngestGuard(p);
        BossJobItem dirty = valid();
        dirty.setSourceUrl("https://evil.com/x");
        IngestGuardResult r = g.filter(List.of(dirty));
        assertEquals(1, r.getReceived());
        assertEquals(1, r.getAccepted());
        assertEquals(0, r.getRejected());
        assertEquals(1, r.getAcceptedItems().size(), "disabled 时 acceptedItems 必须回填，否则调用方入库空列表");
        assertTrue(r.allAccepted());
    }
}
