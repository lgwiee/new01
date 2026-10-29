package com.smartrecruit.job.budget;

import com.smartrecruit.job.budget.dto.BudgetReconcileMismatch;
import com.smartrecruit.job.budget.dto.BudgetSnapshot;
import com.smartrecruit.job.budget.dto.ReserveRequest;
import com.smartrecruit.job.budget.dto.ReserveResponse;
import com.smartrecruit.job.budget.dto.SettleResponse;

/**
 * 每日采集页数额度（T147）。
 *
 * <h3>为什么不叫 "BudgetService" 就算了</h3>
 * 名字里必须带 {@code Crawl}：本服务里已经有一个会花"额度"的东西 ——
 * 工商核验的**天眼AI 按次额度**（{@code CompanyVerification} 那一套）。
 * 两个额度混在一个名字下，将来一定有人把"采集页数"和"核验次数"搞混，
 * 而搞混的后果是"把付费额度当免费页数用掉"。
 *
 * <h3>契约（工单硬要求）</h3>
 * <ul>
 *   <li>{@link #reserve} —— <b>新事务 + 行锁</b>；余额不足直接拒绝，文案必须带数字；</li>
 *   <li>{@link #finish} —— 按实际页数结算，剩余退回；实际 &gt; 预占 → 拒绝且<b>不退款</b>；</li>
 *   <li>没上报的预占单不退（{@link #markUnreported} 只改状态）。</li>
 * </ul>
 */
public interface CrawlBudgetService {

    /**
     * 预占额度。
     *
     * @throws BudgetRefusedException 额度不足（{@code DAILY_LIMIT}）或参数非法
     */
    ReserveResponse reserve(ReserveRequest request);

    /**
     * 按实际页数结算。
     *
     * <p>幂等：重复结算同一张单不会二次退款，返回 {@code alreadySettled=true}。
     *
     * @throws BudgetRefusedException 单号不存在 / 跨日 / 实际 &gt; 预占
     */
    SettleResponse finish(String reservationId, int listPagesUsed, int detailPagesUsed);

    /** 查当天额度（不加锁，仅展示）。 */
    BudgetSnapshot snapshot(Long userId);

    /** 把超时未上报的预占单标记为未上报（不退款）；返回处理条数。 */
    int markUnreported(int olderThanMinutes);

    /**
     * 只读核对某日额度账本（决策 1·每日对账）。
     *
     * <p>不写任何数据：对比 {@code crawl_daily_budget.used} 与"预占单汇总"，
     * 并找出悬挂（长时间未结算）的预占单。发现差集以 {@code BudgetReconcileMismatch} 返回，
     * 并打 WARN —— 额度账本最怕的是慢慢漂。
     *
     * @param date 核对归属日（通常为今天）
     * @return 差集列表（无漂移时为空）
     */
    java.util.List<BudgetReconcileMismatch> reconcile(java.time.LocalDate date);

    /** 当前配置的额度上限（文案与测试用）。 */
    CrawlBudgetProperties properties();
}
