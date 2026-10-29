package com.smartrecruit.job.budget.dto;

import lombok.Data;

import java.time.LocalDate;

/** 预占结果（T147）：告诉调用方"单号 + 今天还剩多少"。 */
@Data
public class ReserveResponse {

    private String reservationId;

    private LocalDate budgetDate;

    private int listPagesReserved;

    private int detailPagesReserved;

    /** 预占后的剩余额度，前端直接显示"今天还能采 N 页列表 / M 条详情"。 */
    private int listPagesRemaining;

    private int detailPagesRemaining;

    private int listPagesLimit;

    private int detailPagesLimit;

    /** 额度校验是否启用（false = 只记账不拦）。 */
    private boolean enforcementEnabled;
}
