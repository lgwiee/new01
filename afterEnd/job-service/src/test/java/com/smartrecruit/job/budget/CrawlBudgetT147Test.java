package com.smartrecruit.job.budget;

import com.smartrecruit.job.budget.dto.ReserveRequest;
import com.smartrecruit.job.budget.dto.ReserveResponse;
import com.smartrecruit.job.budget.dto.SettleResponse;
import com.smartrecruit.job.budget.impl.CrawlBudgetServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T147 任务2 单测：预占 / 结算的五条硬规则。
 *
 * <h3>为什么这些用例都用 mock 而不是真库</h3>
 * 这里验的是**判定逻辑**（什么时候拒、退多少、退不退），不是 InnoDB 的锁行为。
 * 锁行为由 {@code CrawlBudgetConcurrencyT147Test} 用真库 + 两个线程证明 ——
 * 两件事分开验，失败时才能一眼看出是"规则写错"还是"锁没生效"。
 */
@ExtendWith(MockitoExtension.class)
class CrawlBudgetT147Test {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate TODAY = LocalDate.now(ZONE);

    @Mock
    private CrawlDailyBudgetMapper budgetMapper;

    @Mock
    private CrawlPageReservationMapper reservationMapper;

    private CrawlBudgetProperties properties;
    private CrawlBudgetServiceImpl service;

    @BeforeEach
    void setUp() {
        properties = new CrawlBudgetProperties();
        properties.setEnabled(true);
        properties.setListPagesPerDay(60);
        properties.setDetailPagesPerDay(150);
        properties.setZone("Asia/Shanghai");
        service = new CrawlBudgetServiceImpl(budgetMapper, reservationMapper, properties);
    }

    // ---------- 用例 1：超限拒绝 ----------

    @Test
    @DisplayName("用例1 超限拒绝：今日详情已用 140/150，再要 15 页 → DAILY_LIMIT，且文案带数字")
    void reserve_refused_when_exceeding_daily_limit() {
        when(budgetMapper.selectForUpdate(7L, TODAY, "boss")).thenReturn(budgetRow(10L, 7L, TODAY, 0, 140));

        ReserveRequest request = reserveRequest(7L, 0, 15);
        BudgetRefusedException e = assertThrows(BudgetRefusedException.class, () -> service.reserve(request));

        assertEquals(BudgetRefusedException.DAILY_LIMIT, e.getCode());
        // 工单原文要求的文案形状：已用 + 上限 + 本次需要 + 下一步动作
        assertTrue(e.getMessage().contains("今日【BOSS直聘】详情页已用 140/150"), "实际文案：" + e.getMessage());
        assertTrue(e.getMessage().contains("本次需要 15 页"), "实际文案：" + e.getMessage());
        assertTrue(e.getMessage().contains("请明天再试或减少条数"), "实际文案：" + e.getMessage());

        // 关键：拒绝时**一分额度都不能扣**，也不能留下半张预占单。
        verify(budgetMapper, never()).increase(anyLong(), anyInt(), anyInt());
        verify(reservationMapper, never()).insert(any(CrawlPageReservation.class));
    }

    @Test
    @DisplayName("用例1b 列表页与详情页是两个独立计数器：详情满不影响列表")
    void reserve_uses_separate_counters() {
        when(budgetMapper.selectForUpdate(7L, TODAY, "boss")).thenReturn(budgetRow(10L, 7L, TODAY, 0, 150));

        ReserveResponse ok = service.reserve(reserveRequest(7L, 2, 0));

        assertEquals(2, ok.getListPagesReserved());
        assertEquals(0, ok.getDetailPagesReserved());
        assertEquals(58, ok.getListPagesRemaining());
        verify(budgetMapper).increase(10L, 2, 0);
    }

    @Test
    @DisplayName("用例1c 0 页预占直接拒绝（不留空单）")
    void reserve_rejects_zero_pages() {
        assertThrows(IllegalArgumentException.class, () -> service.reserve(reserveRequest(7L, 0, 0)));
        verify(budgetMapper, never()).ensureRow(anyLong(), any(), any());
    }

    // ---------- 用例 2：跨日拒绝 ----------

    @Test
    @DisplayName("用例2 跨日拒绝：昨天的预占单今天结算 → CROSS_DAY，且不退款")
    void finish_refused_when_cross_day() {
        CrawlPageReservation stale = reservation("r-stale", TODAY.minusDays(1), 0, 10);
        when(reservationMapper.selectForUpdate("r-stale")).thenReturn(stale);

        BudgetRefusedException e = assertThrows(BudgetRefusedException.class,
                () -> service.finish("r-stale", 0, 10));

        assertEquals(BudgetRefusedException.CROSS_DAY, e.getCode());
        assertTrue(e.getMessage().contains(TODAY.toString()), "文案要写清今天：实际 " + e.getMessage());
        verify(budgetMapper, never()).decrease(anyLong(), anyInt(), anyInt());
        verify(reservationMapper, never()).updateById(any(CrawlPageReservation.class));
    }

    // ---------- 用例 3：未上报不退 ----------

    @Test
    @DisplayName("用例3 未上报不退：清扫只标状态，额度一分不回")
    void sweep_marks_unreported_without_refund() {
        when(reservationMapper.markUnreported(any(LocalDateTime.class), any(LocalDateTime.class))).thenReturn(3);

        int rows = service.markUnreported(30);

        assertEquals(3, rows);
        ArgumentCaptor<LocalDateTime> before = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(reservationMapper).markUnreported(before.capture(), any(LocalDateTime.class));
        // 30 分钟前 ≈ now-30min（留 90 秒余量，避免用例在整分钟边界上抖动）
        LocalDateTime expected = LocalDateTime.now().minusMinutes(30);
        assertTrue(Math.abs(java.time.Duration.between(expected, before.getValue()).toSeconds()) < 90,
                "清扫阈值应约为 now-30min，实际 " + before.getValue());
        // 核心断言：清扫**不得**调用退款。
        verify(budgetMapper, never()).decrease(anyLong(), anyInt(), anyInt());
    }

    // ---------- 用例 4：实际 > 预占 拒绝 ----------

    @Test
    @DisplayName("用例4 实际>预占：预占 10 页却上报 11 页 → BROWSER_REPORT_INVALID，且不退款")
    void finish_refused_when_actual_exceeds_reserved() {
        CrawlPageReservation reservation = reservation("r-over", TODAY, 0, 10);
        when(reservationMapper.selectForUpdate("r-over")).thenReturn(reservation);

        BudgetRefusedException e = assertThrows(BudgetRefusedException.class,
                () -> service.finish("r-over", 0, 11));

        assertEquals(BudgetRefusedException.BROWSER_REPORT_INVALID, e.getCode());
        assertTrue(e.getMessage().contains("详情 11/10"), "文案要写明超了多少：实际 " + e.getMessage());
        verify(budgetMapper, never()).decrease(anyLong(), anyInt(), anyInt());
        verify(reservationMapper, never()).updateById(any(CrawlPageReservation.class));
    }

    // ---------- 用例 5：正常结算退回 ----------

    @Test
    @DisplayName("用例5 正常结算退回：预占 2 列表 + 10 详情，实际用 1 + 6 → 退 1 页列表、4 页详情")
    void finish_refunds_difference() {
        CrawlPageReservation reservation = reservation("r-ok", TODAY, 2, 10);
        when(reservationMapper.selectForUpdate("r-ok")).thenReturn(reservation);
        when(budgetMapper.selectForUpdate(7L, TODAY, "boss")).thenReturn(budgetRow(10L, 7L, TODAY, 1, 6));

        SettleResponse response = service.finish("r-ok", 1, 6);

        assertEquals(1, response.getListPagesRefunded());
        assertEquals(4, response.getDetailPagesRefunded());
        assertEquals(1, response.getListPagesUsed());
        assertEquals(6, response.getDetailPagesUsed());
        assertFalse(response.isAlreadySettled());
        // 退款必须落在账本行上，且金额正好是差额
        verify(budgetMapper).decrease(10L, 1, 4);
        // 预占单要写终态与实际用量
        ArgumentCaptor<CrawlPageReservation> saved = ArgumentCaptor.forClass(CrawlPageReservation.class);
        verify(reservationMapper).updateById(saved.capture());
        assertEquals(CrawlPageReservation.STATUS_SETTLED, saved.getValue().getStatus());
        assertEquals(1, saved.getValue().getListPagesUsed());
        assertEquals(6, saved.getValue().getDetailPagesUsed());
    }

    @Test
    @DisplayName("用例5b 结算幂等：同一张单结算两次，第二次不退款")
    void finish_is_idempotent() {
        CrawlPageReservation settled = reservation("r-done", TODAY, 2, 10);
        settled.setStatus(CrawlPageReservation.STATUS_SETTLED);
        settled.setListPagesUsed(1);
        settled.setDetailPagesUsed(6);
        when(reservationMapper.selectForUpdate("r-done")).thenReturn(settled);

        SettleResponse response = service.finish("r-done", 1, 6);

        assertTrue(response.isAlreadySettled());
        verify(budgetMapper, never()).decrease(anyLong(), anyInt(), anyInt());
        verify(reservationMapper, never()).updateById(any(CrawlPageReservation.class));
    }

    @Test
    @DisplayName("用例5c 单号不存在：明确报 RESERVATION_NOT_FOUND，不是 NPE")
    void finish_refuses_unknown_reservation() {
        when(reservationMapper.selectForUpdate("nope")).thenReturn(null);

        BudgetRefusedException e = assertThrows(BudgetRefusedException.class,
                () -> service.finish("nope", 0, 1));

        assertEquals(BudgetRefusedException.RESERVATION_NOT_FOUND, e.getCode());
    }

    @Test
    @DisplayName("用例5d 总开关关闭：照记账但不拦（enforcementEnabled=false）")
    void disabled_enforcement_still_books_but_never_refuses() {
        properties.setEnabled(false);
        when(budgetMapper.selectForUpdate(7L, TODAY, "boss")).thenReturn(budgetRow(10L, 7L, TODAY, 60, 150));

        ReserveResponse ok = service.reserve(reserveRequest(7L, 5, 20));

        assertFalse(ok.isEnforcementEnabled());
        verify(budgetMapper).increase(10L, 5, 20);
    }

    // ---------- 辅助 ----------

    private static ReserveRequest reserveRequest(Long userId, int listPages, int detailPages) {
        ReserveRequest request = new ReserveRequest();
        request.setUserId(userId);
        request.setListPages(listPages);
        request.setDetailPages(detailPages);
        request.setPurpose("backfill");
        return request;
    }

    private static CrawlDailyBudget budgetRow(Long id, Long userId, LocalDate date, int listUsed, int detailUsed) {
        CrawlDailyBudget row = new CrawlDailyBudget();
        row.setId(id);
        row.setUserId(userId);
        row.setBudgetDate(date);
        row.setPlatform("boss");
        row.setListPagesUsed(listUsed);
        row.setDetailPagesUsed(detailUsed);
        return row;
    }

    private static CrawlPageReservation reservation(String id, LocalDate date, int listReserved, int detailReserved) {
        CrawlPageReservation r = new CrawlPageReservation();
        r.setReservationId(id);
        r.setUserId(7L);
        r.setBudgetDate(date);
        r.setPlatform("boss");
        r.setListPagesReserved(listReserved);
        r.setDetailPagesReserved(detailReserved);
        r.setListPagesUsed(0);
        r.setDetailPagesUsed(0);
        r.setStatus(CrawlPageReservation.STATUS_RESERVED);
        return r;
    }
}
