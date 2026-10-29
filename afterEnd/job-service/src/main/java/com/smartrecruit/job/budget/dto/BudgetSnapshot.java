package com.smartrecruit.job.budget.dto;

import lombok.Data;

import java.time.LocalDate;

/** 当日额度快照（T147）：给管理端显示"今天还能采多少"。 */
@Data
public class BudgetSnapshot {

    private Long userId;

    private LocalDate budgetDate;

    private int listPagesLimit;

    private int detailPagesLimit;

    private int listPagesUsed;

    private int detailPagesUsed;

    private int listPagesRemaining;

    private int detailPagesRemaining;

    /** 预占中（status=0）的单数。 */
    private int reservingCount;

    /** 今天未上报（status=2）的单数；这些单的额度不会退回。 */
    private int unreportedCount;

    private boolean enforcementEnabled;
}
