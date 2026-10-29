package com.smartrecruit.job.budget;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 采集页数预占单（T147）：一次采集任务一张。
 *
 * <h3>状态机</h3>
 * <pre>
 *   0 预占中 ──finish(actual ≤ reserved)──▶ 1 已结算
 *      └──── 超过 N 分钟没上报 ───────────▶ 2 未上报（额度视为用掉，不退回）
 * </pre>
 *
 * <p><b>为什么"未上报"不退回</b>：退回等于给"把任务杀掉"开了一条免单通道 ——
 * 预占 150 页、跑到一半把进程杀了，额度自动回来，就能无限循环。
 * 风控看的是平台被真实访问了多少页，不看你有没有跑完。
 */
@Data
@TableName("crawl_page_reservation")
public class CrawlPageReservation {

    /** 预占中：额度已扣，等结算。 */
    public static final int STATUS_RESERVED = 0;

    /** 已结算：按实际页数退回差额。 */
    public static final int STATUS_SETTLED = 1;

    /** 未上报：超时/掉线/取消，额度视为用掉。 */
    public static final int STATUS_UNREPORTED = 2;

    @TableId
    private String reservationId;

    private Long userId;

    /** 预占所属日。跨日不可复用同一张预占单。 */
    private LocalDate budgetDate;

    private Integer listPagesReserved;

    private Integer detailPagesReserved;

    /** 结算时写入的实际页数（未结算时为 0）。 */
    private Integer listPagesUsed;

    private Integer detailPagesUsed;

    private Integer status;

    /** backfill = 存量 JD 回填；crawl = 管理端采集任务。 */
    private String purpose;

    /** 业务侧任务标识（crawl_task id / 回填 taskId），排障用，不参与判定。 */
    private String taskRef;

    private LocalDateTime createdAt;

    private LocalDateTime finishedAt;
}
