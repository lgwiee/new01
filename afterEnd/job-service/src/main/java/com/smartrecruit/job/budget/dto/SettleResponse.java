package com.smartrecruit.job.budget.dto;

import lombok.Data;

/**
 * 结算结果（T147）。
 *
 * <p>{@code alreadySettled=true} 表示这张预占单在之前已经结算过，
 * 本次<b>没有产生任何退款</b>（幂等）。前端可以据此提示"该任务已结束"，
 * 而不是把它当成一次成功的重复结算。
 */
@Data
public class SettleResponse {

    private String reservationId;

    /** 这张单属于哪个平台（T168）：差额退的是这个平台的那一行账本。 */
    private String platform;

    /** 1=已结算；2=已标为未上报（此时不会有本次调用，只用于展示）。 */
    private int status;

    private int listPagesReserved;

    private int detailPagesReserved;

    private int listPagesUsed;

    private int detailPagesUsed;

    /** 本次退回的额度（= 预占 - 实际）。 */
    private int listPagesRefunded;

    private int detailPagesRefunded;

    /** 结算后当天剩余。 */
    private int listPagesRemaining;

    private int detailPagesRemaining;

    /** 该预占单此前已结算（本次为幂等空操作）。 */
    private boolean alreadySettled;
}
