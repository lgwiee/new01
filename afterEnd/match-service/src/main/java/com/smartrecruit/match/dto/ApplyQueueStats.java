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
}
