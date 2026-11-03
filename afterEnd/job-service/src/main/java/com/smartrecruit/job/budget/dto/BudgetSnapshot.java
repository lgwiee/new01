package com.smartrecruit.job.budget.dto;

import lombok.Data;

import java.time.LocalDate;

/** 当日额度快照（T147）：给管理端显示"这个平台今天还能采多少"。 */
@Data
public class BudgetSnapshot {

    private Long userId;

    private LocalDate budgetDate;

    /**
     * 这份快照属于哪个平台（T168）。
     *
     * <p>没有它的话，前端拿到一个数组根本分不清哪一条是猎聘、哪一条是智联 ——
     * 而"哪个平台还剩多少"恰恰是这个接口唯一要回答的问题。
     */
    private String platform;

    /** 平台显示名（BOSS直聘 / 猎聘 / 智联招聘），给前端直接渲染，避免前端再抄一份映射。 */
    private String platformLabel;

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
