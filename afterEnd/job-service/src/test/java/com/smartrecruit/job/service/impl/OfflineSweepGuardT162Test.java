package com.smartrecruit.job.service.impl;

import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.company.CompanyVerifyService;
import com.smartrecruit.job.credibility.CredibilityPersistenceService;
import com.smartrecruit.job.exception.OfflineSweepGuardException;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import com.smartrecruit.job.mapper.NotificationMapper;
import com.smartrecruit.job.mapper.SkillTagMapper;
import com.smartrecruit.job.mapper.SpiderLogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * T162：僵尸岗下架扫描的<b>预览</b>与<b>比例护栏</b>。
 *
 * <h3>为什么这一单必须靠单测而不是"真跑一次看看"</h3>
 * 工单给的真实数据是「候选 1565 / 在招 1637 = 95.6%」。若用真库验证
 * {@code force=true} 那条路，等价于<b>当场下架 95.6% 的在招岗位</b>，而下架没有自动恢复
 * （T102：不自动复活，避免抖动）。所以：
 * <ul>
 *   <li>只读的预览 → 打真库验（见交付报告，验收 1）；</li>
 *   <li>超阈值拒绝 → 打真库验（{@code force=false} 本来就不会写，验收 2）；</li>
 *   <li><b>force 放行 / 阈值内放行 / 幂等</b> → 只能在这里用夹具验（验收 3）。</li>
 * </ul>
 *
 * <h3>这组用例守的是什么</h3>
 * 一条线：<b>"不写库"必须能被断言</b>。所以每个用例都显式 verify
 * {@code offlineBatch} 和两个缓存方法"调了几次" —— 只断言返回值是不够的，
 * 返回值正确但偷偷写了一次库，正是这类护栏最典型的失效方式。
 */
@ExtendWith(MockitoExtension.class)
class OfflineSweepGuardT162Test {

    @Mock private JobMapper jobMapper;
    @Mock private JobSkillMapper jobSkillMapper;
    @Mock private SkillTagMapper skillTagMapper;
    @Mock private SpiderLogMapper spiderLogMapper;
    @Mock private CompanyVerifyService companyVerifyService;
    @Mock private NotificationMapper notificationMapper;
    @Mock private CredibilityPersistenceService credibilityPersistence;
    @Mock private JobCacheService jobCache;

    @InjectMocks private JobServiceImpl jobService;

    /** 与工单/真库一致的一组数：1637 在招，其中 1565 条 7 天没出现。 */
    private static final long ACTIVE = 1637L;
    private static final long STALE = 1565L;

    @BeforeEach
    void setUp() {
        // 阈值走默认 0.3。@Value 在纯单测里不会被 Spring 注入，必须手动置入 ——
        // 若忘了置，字段是 0.0，于是"任何候选都会被拒绝"，用例 2 会红。
        ReflectionTestUtils.setField(jobService, "maxRatio", 0.3d);
    }

    // ==================== ① 预览：只读 ====================

    @Test
    @DisplayName("① 预览：给出 1565/1637/0.956 与按平台分布，且一个写操作都没有")
    void preview_isReadOnly_andReportsTheRealNumbers() {
        given(jobMapper.countActiveJobs()).willReturn(ACTIVE);
        given(jobMapper.countStaleJobs(7)).willReturn(STALE);
        given(jobMapper.countStaleBySource(7)).willReturn(List.of(
                sourceRow("liepin", 657), sourceRow("zhilian", 530), sourceRow("boss", 378)));
        given(jobMapper.selectStaleSample(eq(7), anyInt())).willReturn(sampleOf(10));

        Map<String, Object> data = jobService.previewOfflineSweep(7);

        // 三个数必须与工单逐字一致：这是验收 1 的口径，也是调用方判断"该不该跑"的唯一依据。
        assertEquals(7, data.get("days"));
        assertEquals(STALE, data.get("candidates"));
        assertEquals(ACTIVE, data.get("totalActive"));
        assertEquals(0.956d, data.get("ratio"));
        assertEquals(0.3d, data.get("maxRatio"));
        assertEquals(Boolean.TRUE, data.get("wouldBeRejected"));

        @SuppressWarnings("unchecked")
        Map<String, Object> bySource = (Map<String, Object>) data.get("bySource");
        assertEquals(657L, bySource.get("liepin"));
        assertEquals(530L, bySource.get("zhilian"));
        assertEquals(378L, bySource.get("boss"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sample = (List<Map<String, Object>>) data.get("sample");
        assertEquals(10, sample.size());

        // 【本体】预览绝不写库、绝不动缓存。
        // 缓存那两句不是"顺手加的"：evictOnJobChange 会让全站列表缓存失效，
        // 一个"只是看一眼"的按钮若触发全站重建，它就不再是无副作用的观察手段。
        verify(jobMapper, never()).offlineBatch(anyList(), any(), anyString());
        verify(jobMapper, never()).selectStaleIds(anyInt(), anyInt());
        verify(jobCache, never()).evictOnJobChange();
        verify(jobCache, never()).bumpPoolVersion();
    }

    @Test
    @DisplayName("①-b 预览：样本上限恒为 10 条（不是把 1565 条全捞回来）")
    void preview_capsSampleAtTen() {
        given(jobMapper.countActiveJobs()).willReturn(ACTIVE);
        given(jobMapper.countStaleJobs(7)).willReturn(STALE);
        given(jobMapper.countStaleBySource(7)).willReturn(List.of());
        given(jobMapper.selectStaleSample(eq(7), anyInt())).willReturn(sampleOf(10));

        jobService.previewOfflineSweep(7);

        ArgumentCaptor<Integer> limit = ArgumentCaptor.forClass(Integer.class);
        verify(jobMapper).selectStaleSample(eq(7), limit.capture());
        assertEquals(10, limit.getValue());
    }

    // ==================== ② 阈值内放行 ====================

    @Test
    @DisplayName("② 阈值内放行：10% < 30%，正常下架并清缓存")
    void withinThreshold_executes() {
        given(jobMapper.countActiveJobs()).willReturn(1000L);
        given(jobMapper.countStaleJobs(7)).willReturn(100L);
        given(jobMapper.selectStaleIds(7, 500)).willReturn(idsOf(100));
        given(jobMapper.offlineBatch(anyList(), any(LocalDateTime.class),
                eq(JobServiceImpl.OFFLINE_REASON_NOT_IN_LIST_7D))).willReturn(100);

        Map<String, Object> data = jobService.offlineStaleJobs(7, false, "manual");

        assertEquals(100L, data.get("candidates"));
        assertEquals(1000L, data.get("totalActive"));
        assertEquals(0.1d, data.get("ratio"));
        assertEquals(100, data.get("offline"));
        assertEquals("manual", data.get("trigger"));
        assertEquals(0L, data.get("remaining"));

        verify(jobMapper, times(1)).offlineBatch(anyList(), any(LocalDateTime.class),
                eq(JobServiceImpl.OFFLINE_REASON_NOT_IN_LIST_7D));
        // 放行路径必须清缓存（列表里那些岗位已经不该出现了），与预览的要求正好相反。
        verify(jobCache, times(1)).evictOnJobChange();
        verify(jobCache, times(1)).bumpPoolVersion();
    }

    // ==================== ③ 超阈值拒绝 ====================

    @Test
    @DisplayName("③ 超阈值拒绝：95.6% 被挡下，文案含 1565/1637/95.6%/30%，且一行都不改")
    void overThreshold_isRejected_withNumbersInMessage() {
        given(jobMapper.countActiveJobs()).willReturn(ACTIVE);
        given(jobMapper.countStaleJobs(7)).willReturn(STALE);

        OfflineSweepGuardException ex = assertThrows(OfflineSweepGuardException.class,
                () -> jobService.offlineStaleJobs(7, false, "manual"));

        // 工单第 2 条：message 里必须写出「候选 X / 在招 Y = Z%，超过阈值 W%」。
        // 逐项断言而不是 contains 整句：文案可以再润色，这四个数字不能丢。
        String msg = ex.getMessage();
        assertTrue(msg.contains("1565"), "拒绝文案必须带候选数：" + msg);
        assertTrue(msg.contains("1637"), "拒绝文案必须带在招数：" + msg);
        assertTrue(msg.contains("95.6%"), "拒绝文案必须带比例：" + msg);
        assertTrue(msg.contains("30%"), "拒绝文案必须带阈值：" + msg);
        assertTrue(msg.contains("force=true"), "拒绝文案必须给出越过方式：" + msg);

        assertEquals(STALE, ex.getCandidates());
        assertEquals(ACTIVE, ex.getTotalActive());
        assertEquals(0.956d, ex.getRatio());
        assertEquals(0.3d, ex.getThreshold());
        assertEquals(7, ex.getDays());

        // 【最要紧的一条】拒绝路径连 selectStaleIds 都不该跑到 ——
        // 若"先取 id 再判比例"，那 500 个 id 已经进内存了，只差一次 UPDATE 的事。
        verify(jobMapper, never()).selectStaleIds(anyInt(), anyInt());
        verify(jobMapper, never()).offlineBatch(anyList(), any(), anyString());
        verify(jobCache, never()).evictOnJobChange();
        verify(jobCache, never()).bumpPoolVersion();
    }

    // ==================== ④ force 放行 ====================

    @Test
    @DisplayName("④ force=true 越过护栏：同样的 95.6% 放行，但审计里 force=true")
    void force_overridesGuard() {
        given(jobMapper.countActiveJobs()).willReturn(ACTIVE);
        given(jobMapper.countStaleJobs(7)).willReturn(STALE);
        given(jobMapper.selectStaleIds(7, 500)).willReturn(idsOf(500));
        given(jobMapper.offlineBatch(anyList(), any(LocalDateTime.class),
                eq(JobServiceImpl.OFFLINE_REASON_NOT_IN_LIST_7D))).willReturn(500);

        Map<String, Object> data = jobService.offlineStaleJobs(7, true, "manual");

        assertEquals(500, data.get("offline"));
        assertEquals(Boolean.TRUE, data.get("force"));
        assertEquals(0.956d, data.get("ratio"));
        verify(jobMapper, times(1)).offlineBatch(anyList(), any(LocalDateTime.class),
                eq(JobServiceImpl.OFFLINE_REASON_NOT_IN_LIST_7D));
    }

    // ==================== ⑤ 幂等 / 批次上限 ====================

    @Test
    @DisplayName("⑤ 幂等：候选已清空时不再写库（重复执行安全）")
    void idempotent_noCandidates_noWrite() {
        given(jobMapper.countActiveJobs()).willReturn(1637L);
        given(jobMapper.countStaleJobs(7)).willReturn(0L);
        given(jobMapper.selectStaleIds(7, 500)).willReturn(List.of());

        Map<String, Object> data = jobService.offlineStaleJobs(7, false, "cron");

        assertEquals(0L, data.get("candidates"));
        assertEquals(0, data.get("offline"));
        // 没候选就不写、也不清缓存：每天 03:30 的常态是"什么都没发生"，
        // 常态下还去 bump 池版本，等于每天无意义地让推荐缓存失效一次。
        verify(jobMapper, never()).offlineBatch(anyList(), any(), anyString());
        verify(jobCache, never()).evictOnJobChange();
        verify(jobCache, never()).bumpPoolVersion();
    }

    @Test
    @DisplayName("⑤-b 单批上限：candidates 报全量 1565，单轮只改 500，差额进 remaining")
    void batchLimit_reportsFullCandidatesButLimitedWrites() {
        given(jobMapper.countActiveJobs()).willReturn(ACTIVE);
        // 假设未来采集恢复了、比例降到安全区，但候选仍有 120 条：
        // 这里专门断言"candidates 用全量 COUNT 而不是批次长度"，
        // 否则 500 这个上限会把比例算法压成 500/1637=30.6%，护栏判定的就不是真实风险了。
        given(jobMapper.countStaleJobs(7)).willReturn(120L);
        given(jobMapper.selectStaleIds(7, 500)).willReturn(idsOf(120));
        given(jobMapper.offlineBatch(anyList(), any(LocalDateTime.class),
                eq(JobServiceImpl.OFFLINE_REASON_NOT_IN_LIST_7D))).willReturn(120);

        Map<String, Object> data = jobService.offlineStaleJobs(7, true, "manual");

        assertEquals(120L, data.get("candidates"));
        assertEquals(500, data.get("batchLimit"));
        assertEquals(0L, data.get("remaining"));

        // 批次上限必须原样传给 SQL，否则一次会锁全表。
        ArgumentCaptor<Integer> limit = ArgumentCaptor.forClass(Integer.class);
        verify(jobMapper).selectStaleIds(eq(7), limit.capture());
        assertEquals(500, limit.getValue());
    }

    // ==================== ⑥ 边界 / 除零 ====================

    @Test
    @DisplayName("⑥ 边界：比例正好等于阈值时放行（阈值语义是「最多允许」）")
    void exactlyAtThreshold_passes() {
        given(jobMapper.countActiveJobs()).willReturn(100L);
        given(jobMapper.countStaleJobs(7)).willReturn(30L);
        given(jobMapper.selectStaleIds(7, 500)).willReturn(idsOf(30));
        given(jobMapper.offlineBatch(anyList(), any(LocalDateTime.class),
                eq(JobServiceImpl.OFFLINE_REASON_NOT_IN_LIST_7D))).willReturn(30);

        Map<String, Object> data = jobService.offlineStaleJobs(7, false, "cron");

        assertEquals(0.3d, data.get("ratio"));
        assertEquals(30, data.get("offline"));
    }

    @Test
    @DisplayName("⑥-b 在招为 0：比例按 0 处理，不抛除零")
    void noActiveJobs_doesNotDivideByZero() {
        given(jobMapper.countActiveJobs()).willReturn(0L);
        given(jobMapper.countStaleJobs(7)).willReturn(0L);
        given(jobMapper.selectStaleIds(7, 500)).willReturn(List.of());

        Map<String, Object> data = jobService.offlineStaleJobs(7, false, "cron");

        assertEquals(0.0d, data.get("ratio"));
        assertNotNull(data.get("candidates"));
        assertFalse(Boolean.TRUE.equals(data.get("rejected")));
    }

    // ==================== 夹具 ====================

    private static Map<String, Object> sourceRow(String source, long cnt) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("source", source);
        row.put("cnt", cnt);
        return row;
    }

    private static List<Map<String, Object>> sampleOf(int n) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", 1000L + i);
            row.put("title", "Java 开发工程师-" + i);
            row.put("source", i % 2 == 0 ? "boss" : "liepin");
            row.put("lastSeenAt", LocalDateTime.of(2026, 10, 29, 12, 0));
            rows.add(row);
        }
        return rows;
    }

    private static List<Long> idsOf(int n) {
        List<Long> ids = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            ids.add((long) (i + 1));
        }
        return ids;
    }
}
