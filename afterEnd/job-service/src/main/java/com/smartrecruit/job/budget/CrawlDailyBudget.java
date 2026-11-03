package com.smartrecruit.job.budget;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 每日额度账本（T147）：一行 = 一个 user 的一天；T168 起一行 = 一个 user 的<b>一天 + 一个平台</b>。
 *
 * <p>{@code *PagesUsed} 同时包含「已结算的」与「预占中的」—— 预占即扣减，
 * 结算时把差额加回去。这样 {@code 剩余 = 限额 - used} 永远成立，
 * 并发时不需要再"把当天所有预占单加起来"（那需要额外的锁，且容易漏）。
 *
 * <h3>T168：为什么 key 里必须有平台</h3>
 * 60/150 这两个上限的依据只有 BOSS（详情 15–25s/条）。不加平台就把三种完全不同成本的
 * 采集塞进一个计数器，结果是"猎聘把详情花到 150/150，BOSS 一条都跑不了"。
 * 平台一进 key，三本账互不相干：BOSS 用满不影响智联，智联本地提取（0 成本）
 * 也不会白占别人的额度。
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

    /**
     * 平台（T168）：{@code boss} / {@code liepin} / {@code zhilian}，取
     * {@code Platforms} 里的规范名。库里的默认值是 {@code boss}，
     * 与"改造前所有额度都记在 boss 头上"的语义一致（存量行就是这样平移过来的）。
     */
    private String platform;

    private Integer listPagesUsed;

    private Integer detailPagesUsed;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
