package com.smartrecruit.job.budget.dto;

import lombok.Data;

/** 结算请求（T147）：实际用了多少页。 */
@Data
public class FinishRequest {

    private String reservationId;

    /** 实际使用的列表页数。 */
    private int listPagesUsed;

    /** 实际使用的详情页数。 */
    private int detailPagesUsed;
}
