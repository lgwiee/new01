package com.smartrecruit.job.budget.dto;

import lombok.Data;

import java.time.LocalDate;

/**
 * 额度账本对账的差集（决策 1·每日对账）。
 *
 * <p>每条记录代表某 (user, date) 的账本与"预占单汇总"对不上，或存在悬挂的预占单。
 * 只读核对产生，绝不用于写库。
 */
@Data
public class BudgetReconcileMismatch {

    /** 0 = 系统/未识别身份的统一池。 */
    private Long userId;

    /** 额度归属日。 */
    private LocalDate budgetDate;

    /**
     * 按不变量算出"账本 should be 的已用量"：
     * 已结算单记实际用量，未结算单（预占中/未上报）记全额预占量。
     */
    private int listPagesExpected;
    private int listPagesActual;
    private int detailPagesExpected;
    private int detailPagesActual;

    /**
     * 悬挂的预占单数量：状态仍是 {@code RESERVED} 且超过阈值时间未结算
     * （额度被永久冻结、永远退不回来）。这是"额度慢慢漂"的真正来源。
     */
    private int stuckReservations;

    /** 人类可读的差集说明。 */
    private String reason;
}
