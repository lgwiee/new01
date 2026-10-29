package com.smartrecruit.job.budget;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 每日额度账本（T147）：一行 = 一个 user 的一天。
 *
 * <p>{@code *PagesUsed} 同时包含「已结算的」与「预占中的」—— 预占即扣减，
 * 结算时把差额加回去。这样 {@code 剩余 = 限额 - used} 永远成立，
 * 并发时不需要再"把当天所有预占单加起来"（那需要额外的锁，且容易漏）。
 */
@Data
@TableName("crawl_daily_budget")
public class CrawlDailyBudget {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 0 = 系统/未识别身份的统一池。真实用户取其 token 里的 userId。 */
    private Long userId;

    /** 额度归属日，按 {@code crawl.budget.zone}（默认 Asia/Shanghai）由后端计算。 */
    private LocalDate budgetDate;

    private Integer listPagesUsed;

    private Integer detailPagesUsed;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
