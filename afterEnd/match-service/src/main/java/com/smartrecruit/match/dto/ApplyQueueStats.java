package com.smartrecruit.match.dto;

import lombok.Data;

/** 顶部统计卡：各状态计数（文档 §2 要 PENDING/APPROVED/SENT/REJECTED）。 */
@Data
public class ApplyQueueStats {

    private int pending;
    private int approved;
    private int sent;
    private int rejected;

    /** FAILED 不在文档的四个卡里，但单独给出，便于失败重试提示。 */
    private int failed;

    /**
     * T230 按来源计数（不分状态）：「我搜到的」/「对方找来的」两个分组的角标。
     * 与上面的状态卡是两个维度 —— 同一条记录既算进某个状态卡，也算进某一个来源。
     */
    private int searchCount;

    private int inboundCount;
}
