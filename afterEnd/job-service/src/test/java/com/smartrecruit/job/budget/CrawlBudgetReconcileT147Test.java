package com.smartrecruit.job.budget;

import com.smartrecruit.job.budget.dto.BudgetReconcileMismatch;
import com.smartrecruit.job.budget.impl.CrawlBudgetServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * 决策 1·每日对账单测：校验 reconcile 的两条漂移检测。
 *
 * <p>只验判定逻辑（不变量是否相等、悬挂单是否识别），不验 InnoDB；用 mock 的 mapper。
 */
@ExtendWith(MockitoExtension.class)
class CrawlBudgetReconcileT147Test {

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

    @Test
    @DisplayName("对账·健康：账本 used == 预占单汇总 → 无漂移")
    void healthy_noMismatch() {
        CrawlDailyBudget row = budgetRow(10L, 7L, TODAY, 5, 6);
        when(budgetMapper.selectByDate(TODAY)).thenReturn(List.of(row));
        // 一张已结算单：预占 5/10，实际用 5/6 → 账本应记 5/6。
        CrawlPageReservation settled = reservation("r-ok", TODAY, 7L, 5, 10, 5, 6,
                CrawlPageReservation.STATUS_SETTLED, LocalDateTime.now(ZONE));
        when(reservationMapper.selectByBudgetDate(TODAY)).thenReturn(List.of(settled));

        List<BudgetReconcileMismatch> mismatches = service.reconcile(TODAY);

        assertTrue(mismatches.isEmpty(), "健康的账本不应报漂移，实际：" + mismatches);
    }

    @Test
    @DisplayName("对账·数值漂移：账本 used 与预占单汇总不等 → 报差集 + WARN")
    void drift_reportsMismatchAndWarns() {
        CrawlDailyBudget row = budgetRow(10L, 7L, TODAY, 9, 6); // 实际列表页 9
        when(budgetMapper.selectByDate(TODAY)).thenReturn(List.of(row));
        CrawlPageReservation settled = reservation("r-ok", TODAY, 7L, 5, 10, 5, 6,
                CrawlPageReservation.STATUS_SETTLED, LocalDateTime.now(ZONE));
        when(reservationMapper.selectByBudgetDate(TODAY)).thenReturn(List.of(settled));

        ListAppender<ILoggingEvent> appender = attachAppender();
        try {
            List<BudgetReconcileMismatch> mismatches = service.reconcile(TODAY);

            assertEquals(1, mismatches.size(), "应报 1 处漂移");
            BudgetReconcileMismatch m = mismatches.get(0);
            assertEquals(7L, m.getUserId());
            assertEquals(5, m.getListPagesExpected());
            assertEquals(9, m.getListPagesActual());
            assertTrue(m.getReason().contains("列表页 预期 5 / 实际 9"), "原因应包含差集说明：" + m.getReason());
            // 发现差集必须打 WARN，不能静默。
            boolean warned = appender.list.stream()
                    .anyMatch(e -> e.getLevel() == Level.WARN && e.getFormattedMessage().contains("[对账]"));
            assertTrue(warned, "发现差集必须打 WARN；实际日志：" + appender.list);
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    @DisplayName("对账·悬挂预占单：RESERVED 且超阈值未结算 → 报差集（额度被冻结）")
    void stuck_reservation_reportsMismatch() {
        // 账本 used 记全额预占（5/10），与"未结算=记全额"的不变量本身一致。
        CrawlDailyBudget row = budgetRow(10L, 7L, TODAY, 5, 10);
        when(budgetMapper.selectByDate(TODAY)).thenReturn(List.of(row));
        // 一张预占单悬挂了 3 小时（远超 120 分钟阈值），永远退不回。
        CrawlPageReservation stuck = reservation("r-stuck", TODAY, 7L, 5, 10, 0, 0,
                CrawlPageReservation.STATUS_RESERVED, LocalDateTime.now(ZONE).minusHours(3));
        when(reservationMapper.selectByBudgetDate(TODAY)).thenReturn(List.of(stuck));

        List<BudgetReconcileMismatch> mismatches = service.reconcile(TODAY);

        assertEquals(1, mismatches.size(), "应报 1 处漂移（悬挂）");
        BudgetReconcileMismatch m = mismatches.get(0);
        assertEquals(1, m.getStuckReservations());
        assertTrue(m.getReason().contains("悬挂"), "原因应说明预占单悬挂：" + m.getReason());
        // 不变量本身没破，所以不应出现数值差集描述。
        assertFalse(m.getReason().contains("预期"), "悬挂单不应误报数值差集：" + m.getReason());
    }

    // ==================== 日志捕获 ====================

    private static ListAppender<ILoggingEvent> attachAppender() {
        Logger logger = (Logger) LoggerFactory.getLogger(CrawlBudgetServiceImpl.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    private static void detachAppender(ListAppender<ILoggingEvent> appender) {
        Logger logger = (Logger) LoggerFactory.getLogger(CrawlBudgetServiceImpl.class);
        logger.detachAppender(appender);
        appender.stop();
    }

    // ==================== 辅助 ====================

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

    private static CrawlPageReservation reservation(String id, LocalDate date, Long userId,
                                                   int listReserved, int detailReserved,
                                                   int listUsed, int detailUsed, int status,
                                                   LocalDateTime createdAt) {
        CrawlPageReservation r = new CrawlPageReservation();
        r.setReservationId(id);
        r.setUserId(userId);
        r.setBudgetDate(date);
        r.setPlatform("boss");
        r.setListPagesReserved(listReserved);
        r.setDetailPagesReserved(detailReserved);
        r.setListPagesUsed(listUsed);
        r.setDetailPagesUsed(detailUsed);
        r.setStatus(status);
        r.setCreatedAt(createdAt);
        return r;
    }
}
