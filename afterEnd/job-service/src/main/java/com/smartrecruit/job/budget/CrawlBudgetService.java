package com.smartrecruit.job.budget;

import com.smartrecruit.job.budget.dto.BudgetReconcileMismatch;
import com.smartrecruit.job.budget.dto.BudgetOverview;
import com.smartrecruit.job.budget.dto.BudgetSnapshot;
import com.smartrecruit.job.budget.dto.ReserveRequest;
import com.smartrecruit.job.budget.dto.ReserveResponse;
import com.smartrecruit.job.budget.dto.SettleResponse;
import com.smartrecruit.job.platform.Platforms;

/**
 * 每日采集页数额度（T147；T168 起<b>按平台分账</b>）。
 *
 * <h3>为什么不叫 "BudgetService" 就算了</h3>
 * 名字里必须带 {@code Crawl}：本服务里已经有一个会花"额度"的东西 ——
 * 工商核验的**天眼AI 按次额度**（{@code CompanyVerification} 那一套）。
 * 两个额度混在一个名字下，将来一定有人把"采集页数"和"核验次数"搞混，
 * 而搞混的后果是"把付费额度当免费页数用掉"。
 *
 * <h3>契约（工单硬要求）</h3>
 * <ul>
 *   <li>{@link #reserve} —— <b>新事务 + 行锁</b>；余额不足直接拒绝，文案必须带数字<b>和平台名</b>；</li>
 *   <li>{@link #finish} —— 按实际页数结算，剩余退回<b>到这张单所属平台的那一行</b>；
 *       实际 &gt; 预占 → 拒绝且<b>不退款</b>；</li>
 *   <li>没上报的预占单不退（{@link #markUnreported} 只改状态）。</li>
 * </ul>
 *
 * <h3>T168：为什么每个方法都要能带平台</h3>
 * 额度的上限是<b>平台属性</b>（BOSS 详情 15–25s/条 ⇒ 150/天，智联详情走本地提取 ⇒ 0 成本）。
 * 不带平台的接口会逼调用方把"我这是哪个平台的页数"丢掉，而丢了之后
 * 账本只能三平台合用一本 —— 这正是改造前"猎聘花光、BOSS 跑不了"的成因。
 */
public interface CrawlBudgetService {

    /**
     * 预占额度（平台取自 {@link ReserveRequest#getPlatform()}，缺省按 {@link Platforms#DEFAULT}）。
     *
     * @throws BudgetRefusedException 额度不足（{@code DAILY_LIMIT}）或参数非法
     */
    ReserveResponse reserve(ReserveRequest request);

    /**
     * 工单原文口径的便捷重载：{@code reserve(platform, list, detail)}。
     *
     * <p>它只是给 {@link ReserveRequest} 填好三个字段再委托，没有第二套逻辑 ——
     * 保留它是为了让调用点读起来就是"我替哪个平台预占几页"，
     * 而不必每次都 new 一个 DTO 再 setPlatform。
     */
    default ReserveResponse reserve(String platform, int listPages, int detailPages) {
        ReserveRequest request = new ReserveRequest();
        request.setPlatform(platform);
        request.setListPages(listPages);
        request.setDetailPages(detailPages);
        return reserve(request);
    }

    /**
     * 按实际页数结算（平台取<b>预占单上记的那个</b>）。
     *
     * <p>幂等：重复结算同一张单不会二次退款，返回 {@code alreadySettled=true}。
     *
     * @throws BudgetRefusedException 单号不存在 / 跨日 / 实际 &gt; 预占
     */
    SettleResponse finish(String reservationId, int listPagesUsed, int detailPagesUsed);

    /**
     * 查当天额度（不加锁，仅展示）—— <b>BOSS 那一份</b>。
     *
     * <p>保留这个单参重载纯为兼容：调用方如果不关心平台，看到的就是改造前那套数字
     * （= boss）。新代码请用 {@link #snapshot(Long, String)} 或 {@link #overview(Long)}。
     */
    default BudgetSnapshot snapshot(Long userId) {
        return snapshot(userId, Platforms.DEFAULT);
    }

    /** 查某平台当天额度（不加锁，仅展示）。 */
    BudgetSnapshot snapshot(Long userId, String platform);

    /**
     * 管理端用的整体视图：<b>按平台各一份</b>，外加顶层旧字段（取 boss）以兼容旧前端。
     *
     * <p>为什么不是直接返回 {@code List}：旧前端读的是 {@code data.listPagesRemaining}，
     * 换成数组会立刻白屏。所以返回对象，数组放在 {@code platforms} 字段里 ——
     * 新旧两代前端可以同时工作，不必"前后端一起发版"。
     */
    BudgetOverview overview(Long userId);

    /** 把超时未上报的预占单标记为未上报（不退款）；返回处理条数。 */
    int markUnreported(int olderThanMinutes);

    /**
     * 只读核对某日额度账本（决策 1·每日对账）。
     *
     * <p>不写任何数据：对比 {@code crawl_daily_budget.used} 与"预占单汇总"，
     * 并找出悬挂（长时间未结算）的预占单。发现差集以 {@code BudgetReconcileMismatch} 返回，
     * 并打 WARN —— 额度账本最怕的是慢慢漂。
     *
     * <p>T168：核对口径是 <b>(user, date, platform)</b> 三元组。三平台各核各的，
     * 不能加总后再比 —— 加总等于把"分账"这件事又抹平了。
     *
     * @param date 核对归属日（通常为今天）
     * @return 差集列表（无漂移时为空）
     */
    java.util.List<BudgetReconcileMismatch> reconcile(java.time.LocalDate date);

    /** 当前配置的额度上限（文案与测试用）。 */
    CrawlBudgetProperties properties();
}
