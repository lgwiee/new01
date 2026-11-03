package com.smartrecruit.job.budget.impl;

import com.smartrecruit.job.budget.BudgetRefusedException;
import com.smartrecruit.job.budget.CrawlBudgetProperties;
import com.smartrecruit.job.budget.CrawlBudgetService;
import com.smartrecruit.job.budget.CrawlDailyBudget;
import com.smartrecruit.job.budget.CrawlDailyBudgetMapper;
import com.smartrecruit.job.budget.CrawlPageReservation;
import com.smartrecruit.job.budget.CrawlPageReservationMapper;
import com.smartrecruit.job.budget.dto.BudgetOverview;
import com.smartrecruit.job.budget.dto.BudgetReconcileMismatch;
import com.smartrecruit.job.budget.dto.BudgetSnapshot;
import com.smartrecruit.job.budget.dto.ReserveRequest;
import com.smartrecruit.job.budget.dto.ReserveResponse;
import com.smartrecruit.job.budget.dto.SettleResponse;
import com.smartrecruit.job.platform.Platforms;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 每日采集页数额度实现（T147；T168 起<b>按平台分账</b>）。
 *
 * <h3>为什么两个方法都是 {@code REQUIRES_NEW}</h3>
 * <b>预占必须立刻提交</b>：调用它的是"提交采集任务"的请求线程，
 * 预占之后还有建任务、丢线程池等一堆动作，任何一步失败都可能把外层事务回滚掉 ——
 * 一旦预占被回滚，额度就白扣了（不，是白<b>没</b>扣：任务已经在跑，账上却没扣）。
 * 反过来，如果外层事务很长（比如回填要跑几分钟），把预占挂在里面意味着
 * <b>行锁被持有几分钟</b>：这期间所有采集提交全部堵在 {@code FOR UPDATE} 上。
 *
 * <p>{@code rollbackFor = Exception.class} 必须显式写：Spring 默认只对
 * {@code RuntimeException} 回滚，而额度不足抛的是我们自己的
 * {@link BudgetRefusedException}（它确实是 RuntimeException，但显式声明能挡住
 * 以后有人把它改成受检异常的那一天 —— 那天额度就会"扣了但没记"）。
 *
 * <h3>并发为什么不会超支</h3>
 * 三句话：① 先 {@code ensureRow} 保证当天那一行一定存在；② {@code SELECT ... FOR UPDATE}
 * 锁住它；③ 在锁内做"余额够不够"的判断与扣减。第二个线程会阻塞在第 ②，
 * 等第一个提交后才读到扣减后的数 —— 于是"只剩 1 页、两个线程各要 1 页"
 * 必然是"一个成功、一个拿到 0/150 的余额被拒"。
 *
 * <h3>T168：锁的是"某平台那一行"，不是"这一天"</h3>
 * 锁粒度从 (user, date) 变成 (user, date, platform)。这既是"三平台互不影响"的
 * 实现细节，也是它的<b>定义</b>：如果还锁在 (user, date) 上，BOSS 的预占会挡住
 * 智联的预占 —— 页面上看起来是两本账，实际行为还是共用一把锁。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CrawlBudgetServiceImpl implements CrawlBudgetService {

    /**
     * 管理端额度条要展示的平台，<b>顺序固定</b>。
     *
     * <p>只有这三个：它们是 {@code Platforms} 里登记过的全部平台。
     * 库里若出现第四种 platform（配置写错、手工插入），不会被这里列出来 ——
     * 刻意的，因为"额度条上突然多一行未知平台"会让管理员以为系统出了新功能。
     * 那种行会在 {@link #reconcile} 里照常核对，不静默丢。
     */
    private static final List<String> DISPLAY_PLATFORMS =
            List.of(Platforms.BOSS, Platforms.LIEPIN, Platforms.ZHILIAN);

    private final CrawlDailyBudgetMapper budgetMapper;
    private final CrawlPageReservationMapper reservationMapper;
    private final CrawlBudgetProperties properties;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public ReserveResponse reserve(ReserveRequest request) {
        int needList = Math.max(0, request.getListPages());
        int needDetail = Math.max(0, request.getDetailPages());
        if (needList == 0 && needDetail == 0) {
            // 0 页的预占没有业务含义，且会让"预占单行数"失真（排查时全是空单）。
            // 宁可在这里报错，也不要静默写一张永远退不掉的空单。
            throw new IllegalArgumentException("预占页数不能都为 0（listPages 和 detailPages 至少有一个 > 0）");
        }

        Long userId = request.getUserId() == null ? 0L : request.getUserId();
        // T168：平台先归一（zhipin → boss），再进 key。整条链路（账本/预占单/文案/日志）
        // 只用这一个值，不在中途再转换一次 —— 转两次必然有一次忘了转。
        String platform = Platforms.normalize(request.getPlatform());
        LocalDate today = LocalDate.now(properties.zoneId());

        // ① 保证当天那一行存在 —— 没有行就没有东西可锁（见 Mapper#ensureRow 的说明）。
        budgetMapper.ensureRow(userId, today, platform);
        // ② 锁住这一天的这个平台。事务提交/回滚前，别的预占线程会阻塞在这一句上。
        CrawlDailyBudget row = budgetMapper.selectForUpdate(userId, today, platform);
        if (row == null) {
            // 理论上不可达：ensureRow 刚插入过。真到了这里说明有更强的问题（表被清空/权限），
            // 宁可报错也不要"当作 0 已用"继续 —— 那等于额度校验失效。
            throw new IllegalStateException("额度账本行不存在（user=" + userId + ", date=" + today
                    + ", platform=" + platform + "），拒绝在无账本状态下预占");
        }

        int listLimit = properties.listLimitOf(platform);
        int detailLimit = properties.detailLimitOf(platform);
        int listUsed = nz(row.getListPagesUsed());
        int detailUsed = nz(row.getDetailPagesUsed());

        // ③ 锁内判断：不足就直接拒绝，文案必须带数字（工单要求"拒绝文案必须带数字"）
        //    且带平台名（T168：三本账分开了，不写平台名就不知道是哪个平台满了 ——
        //    "今日详情页已用 150/150"在分平台之后是一句歧义话）。
        if (properties.isEnabled()) {
            if (listUsed + needList > listLimit) {
                throw new BudgetRefusedException(BudgetRefusedException.DAILY_LIMIT,
                        refusal(platform, "列表页", listUsed, listLimit, needList));
            }
            if (detailUsed + needDetail > detailLimit) {
                throw new BudgetRefusedException(BudgetRefusedException.DAILY_LIMIT,
                        refusal(platform, "详情页", detailUsed, detailLimit, needDetail));
            }
        }

        // ④ 扣减 + 建预占单（同一事务：要么都成，要么都不成）。
        budgetMapper.increase(row.getId(), needList, needDetail);

        CrawlPageReservation reservation = new CrawlPageReservation();
        reservation.setReservationId(UUID.randomUUID().toString().replace("-", ""));
        reservation.setUserId(userId);
        reservation.setBudgetDate(today);
        reservation.setPlatform(platform);
        reservation.setListPagesReserved(needList);
        reservation.setDetailPagesReserved(needDetail);
        reservation.setListPagesUsed(0);
        reservation.setDetailPagesUsed(0);
        reservation.setStatus(CrawlPageReservation.STATUS_RESERVED);
        reservation.setPurpose(truncate(request.getPurpose(), 40));
        reservation.setTaskRef(truncate(request.getTaskRef(), 64));
        reservation.setCreatedAt(LocalDateTime.now());
        reservationMapper.insert(reservation);

        ReserveResponse response = new ReserveResponse();
        response.setReservationId(reservation.getReservationId());
        response.setBudgetDate(today);
        response.setPlatform(platform);
        response.setListPagesReserved(needList);
        response.setDetailPagesReserved(needDetail);
        response.setListPagesLimit(listLimit);
        response.setDetailPagesLimit(detailLimit);
        response.setListPagesRemaining(Math.max(0, listLimit - (listUsed + needList)));
        response.setDetailPagesRemaining(Math.max(0, detailLimit - (detailUsed + needDetail)));
        response.setEnforcementEnabled(properties.isEnabled());

        log.info("[T168] 预占成功：user={}, date={}, 平台={}（{}）, 列表 {}/{}（剩 {}）, 详情 {}/{}（剩 {}）, "
                        + "purpose={}, ref={}, id={}",
                userId, today, platform, Platforms.displayName(platform),
                needList, listLimit, response.getListPagesRemaining(),
                needDetail, detailLimit, response.getDetailPagesRemaining(),
                reservation.getPurpose(), reservation.getTaskRef(), reservation.getReservationId());
        return response;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public SettleResponse finish(String reservationId, int listPagesUsed, int detailPagesUsed) {
        if (reservationId == null || reservationId.isBlank()) {
            throw new BudgetRefusedException(BudgetRefusedException.RESERVATION_NOT_FOUND,
                    "预占单号为空，无法结算");
        }
        int actualList = Math.max(0, listPagesUsed);
        int actualDetail = Math.max(0, detailPagesUsed);

        // ① 锁住这张预占单：并发/重复结算只有第一个能走到退款。
        CrawlPageReservation reservation = reservationMapper.selectForUpdate(reservationId);
        if (reservation == null) {
            throw new BudgetRefusedException(BudgetRefusedException.RESERVATION_NOT_FOUND,
                    "预占单不存在：" + reservationId + "（可能已被清理，或调用方拿错了单号）");
        }

        // T168：结算的账本行由**预占单自己**决定，不由调用方传 —— 调用方传平台就意味着
        // 它有机会把一张猎聘单结算到 boss 那一行（退错账），而这里没有校验能发现它。
        // 预占单在 reserve 时就把平台记下了，那是唯一可信的来源。
        String platform = Platforms.normalize(reservation.getPlatform());

        // ② 幂等：已结算/已标记未上报的单，直接返回当前事实，绝不二次退款。
        if (!Integer.valueOf(CrawlPageReservation.STATUS_RESERVED).equals(reservation.getStatus())) {
            SettleResponse idempotent = view(reservation);
            idempotent.setAlreadySettled(true);
            // remaining 必须按**当前账本**回填，不能留 0：
            // 前端拿这份响应渲染"今天还剩 N 页"，留 0 会显示成"额度用光了"，
            // 而真相是"这张单早就结完了，额度可能还有一大半"。
            fillRemaining(idempotent, reservation.getUserId(), reservation.getBudgetDate(), platform);
            log.info("[T168] 重复结算被忽略：id={}, 平台={}, 当前状态={}",
                    reservationId, platform, reservation.getStatus());
            return idempotent;
        }

        // ③ 跨日不可复用：昨天的单今天结算，说明任务挂了一夜。
        //    此时退回额度会让"昨天超支、今天补账"，账期直接错乱；所以拒绝且不退款。
        LocalDate today = LocalDate.now(properties.zoneId());
        if (!today.equals(reservation.getBudgetDate())) {
            throw new BudgetRefusedException(BudgetRefusedException.CROSS_DAY,
                    "预占单属于 " + reservation.getBudgetDate() + "，今天是 " + today
                            + "，跨日不可复用（额度已按预占计，不退回）");
        }

        int reservedList = nz(reservation.getListPagesReserved());
        int reservedDetail = nz(reservation.getDetailPagesReserved());

        // ④ 实际 > 预占：直接拒绝，且**不退款**。
        //    这是"绕过"的唯一可见证据 —— 预占 15 页却上报用了 40 页，
        //    要么采集端上报口径变了，要么有人在手改上报数据。两种都必须人工看一眼。
        if (actualList > reservedList || actualDetail > reservedDetail) {
            throw new BudgetRefusedException(BudgetRefusedException.BROWSER_REPORT_INVALID,
                    "上报页数超过预占（平台 " + Platforms.displayName(platform) + "）：列表 " + actualList + "/" + reservedList
                            + "，详情 " + actualDetail + "/" + reservedDetail
                            + "。拒绝结算且不退回额度（按预占全额计），请检查采集端上报口径");
        }

        int refundList = reservedList - actualList;
        int refundDetail = reservedDetail - actualDetail;

        // ⑤ 退回差额（行锁仍在预算行上 —— 这里按 (user, date, platform) 重新锁一次，
        //    因为 finish 的事务与 reserve 不是同一个，不能假设自己已经持有那把锁）。
        budgetMapper.ensureRow(reservation.getUserId(), reservation.getBudgetDate(), platform);
        CrawlDailyBudget row = budgetMapper.selectForUpdate(
                reservation.getUserId(), reservation.getBudgetDate(), platform);
        if (row != null && (refundList > 0 || refundDetail > 0)) {
            budgetMapper.decrease(row.getId(), refundList, refundDetail);
        }

        // ⑥ 写终态。用 UpdateWrapper 语义（BaseMapper.updateById 会跳过 null 字段，
        //    这里所有字段都非 null，updateById 足够，且能顺带写 finished_at）。
        reservation.setStatus(CrawlPageReservation.STATUS_SETTLED);
        reservation.setListPagesUsed(actualList);
        reservation.setDetailPagesUsed(actualDetail);
        reservation.setFinishedAt(LocalDateTime.now());
        reservationMapper.updateById(reservation);

        int listUsedAfter = row == null ? 0 : Math.max(0, nz(row.getListPagesUsed()) - refundList);
        int detailUsedAfter = row == null ? 0 : Math.max(0, nz(row.getDetailPagesUsed()) - refundDetail);

        SettleResponse response = view(reservation);
        response.setListPagesRefunded(refundList);
        response.setDetailPagesRefunded(refundDetail);
        response.setListPagesRemaining(Math.max(0, properties.listLimitOf(platform) - listUsedAfter));
        response.setDetailPagesRemaining(Math.max(0, properties.detailLimitOf(platform) - detailUsedAfter));

        log.info("[T168] 结算完成：id={}, 平台={}, 列表 {}/{}（退 {}）, 详情 {}/{}（退 {}）, 剩余 列表 {} / 详情 {}",
                reservationId, platform, actualList, reservedList, refundList, actualDetail, reservedDetail, refundDetail,
                response.getListPagesRemaining(), response.getDetailPagesRemaining());
        return response;
    }

    @Override
    public BudgetSnapshot snapshot(Long userId, String platform) {
        Long uid = userId == null ? 0L : userId;
        String key = Platforms.normalize(platform);
        LocalDate today = LocalDate.now(properties.zoneId());
        CrawlDailyBudget row = budgetMapper.selectByUserAndDate(uid, today, key);

        int listUsed = row == null ? 0 : nz(row.getListPagesUsed());
        int detailUsed = row == null ? 0 : nz(row.getDetailPagesUsed());
        int listLimit = properties.listLimitOf(key);
        int detailLimit = properties.detailLimitOf(key);

        BudgetSnapshot snapshot = new BudgetSnapshot();
        snapshot.setUserId(uid);
        snapshot.setBudgetDate(today);
        snapshot.setPlatform(key);
        snapshot.setPlatformLabel(Platforms.displayName(key));
        snapshot.setListPagesLimit(listLimit);
        snapshot.setDetailPagesLimit(detailLimit);
        snapshot.setListPagesUsed(listUsed);
        snapshot.setDetailPagesUsed(detailUsed);
        snapshot.setListPagesRemaining(Math.max(0, listLimit - listUsed));
        snapshot.setDetailPagesRemaining(Math.max(0, detailLimit - detailUsed));
        snapshot.setReservingCount(reservationMapper.countByUserAndDate(uid, today, key,
                CrawlPageReservation.STATUS_RESERVED));
        snapshot.setUnreportedCount(reservationMapper.countByUserAndDate(uid, today, key,
                CrawlPageReservation.STATUS_UNREPORTED));
        snapshot.setEnforcementEnabled(properties.isEnabled());
        return snapshot;
    }

    @Override
    public BudgetOverview overview(Long userId) {
        Long uid = userId == null ? 0L : userId;

        List<BudgetSnapshot> platforms = DISPLAY_PLATFORMS.stream()
                .map(p -> snapshot(uid, p))
                .collect(Collectors.toList());

        // 顶层旧字段取 boss：改造前那一本账主要就是 BOSS 在花（BOSS 也是唯一有风控红线的平台），
        // 所以"旧接口看到的值 = 改造前那个池子的值"，前端不改也不会显示成 0。
        BudgetSnapshot boss = platforms.get(0);

        BudgetOverview overview = new BudgetOverview();
        overview.setUserId(uid);
        overview.setBudgetDate(boss.getBudgetDate());
        overview.setPlatform(boss.getPlatform());
        overview.setListPagesLimit(boss.getListPagesLimit());
        overview.setDetailPagesLimit(boss.getDetailPagesLimit());
        overview.setListPagesUsed(boss.getListPagesUsed());
        overview.setDetailPagesUsed(boss.getDetailPagesUsed());
        overview.setListPagesRemaining(boss.getListPagesRemaining());
        overview.setDetailPagesRemaining(boss.getDetailPagesRemaining());
        overview.setReservingCount(boss.getReservingCount());
        overview.setUnreportedCount(boss.getUnreportedCount());
        overview.setEnforcementEnabled(boss.isEnforcementEnabled());
        overview.setPlatforms(platforms);
        return overview;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public int markUnreported(int olderThanMinutes) {
        int minutes = Math.max(1, olderThanMinutes);
        LocalDateTime now = LocalDateTime.now();
        int rows = reservationMapper.markUnreported(now.minusMinutes(minutes), now);
        if (rows > 0) {
            // 刻意用 info 而不是 warn：这是"清扫"不是"故障"。
            // 但它一定意味着**额度被真实消耗掉了**，所以要打出来，方便和"今天怎么少了 15 页"对上账。
            log.info("[T168] 标记 {} 张超时未上报的预占单（超过 {} 分钟），额度不退回", rows, minutes);
        }
        return rows;
    }

    @Override
    public CrawlBudgetProperties properties() {
        return properties;
    }

    /**
     * 只读核对某日额度账本（决策 1·每日对账）。
     *
     * <h3>不变量</h3>
     * 预占即把额度加进 {@code used}，结算时把差额减回去。于是任意时刻：
     * <pre>
     *   budget.used == Σ(已结算单的实际用量) + Σ(未结算单的全额预占量)
     * </pre>
     * 后者涵盖"预占中"与"未上报"两种状态——它们的额度都冻结在预占单上，
     * 账本 used 本来就记全额（这是刻意的反绕过设计，不是 bug）。
     *
     * <p>T168：上式<b>按 (user, date, platform) 逐本账各算一遍</b>。
     * 把三个平台加总后再比是错的 —— 加总恰好会掩盖"猎聘的单结算到了 boss 那一行"
     * 这种最需要被发现的错账（总额对得上，两本账各错一半）。
     *
     * <h3>两种漂移</h3>
     * <ul>
     *   <li><b>账本数值漂移</b>：上式两边不等 → 多半是账本被外部改过、或某次结算没把差额减回去；
     *       这种必须 WARN，因为它藏不住也解释不清。</li>
     *   <li><b>悬挂预占单</b>：状态仍是 {@code RESERVED} 且超过 {@code STUCK_THRESHOLD_MINUTES}
     *       还没结算 → 额度被永久冻结、永远退不回来，是"额度慢慢漂"的真正来源
     *       （正常的在途任务、刚提交的采集不会触发，因为它们的预占单还"年轻"）。</li>
     * </ul>
     *
     * <h3>为什么只查 RESERVED 不计 UNREPORTED</h3>
     * {@code UNREPORTED} 是清扫（阈值 30 分钟）后的"故意冻结"，不该再报警；
     * 真正异常的是"该被清扫却还挂着 RESERVED"的单子。
     */
    @Override
    public List<BudgetReconcileMismatch> reconcile(LocalDate date) {
        // 阈值用常量写死：清扫是 30 分钟，这里取 2 小时 —— 远大于清扫窗口，
        // 避免把"刚提交、还在跑"的正常任务误报成漂移。
        final int STUCK_THRESHOLD_MINUTES = 120;

        List<CrawlDailyBudget> rows = budgetMapper.selectByDate(date);
        List<CrawlPageReservation> reservations = reservationMapper.selectByBudgetDate(date);

        // 按 (user, platform) 聚合当天的预占单 —— 与账本的唯一键同一个维度。
        // key 用字符串拼接而不是自定义 record：这个 Map 只在方法内活着，
        // 为它引入一个只为对账存在的类型，不如让 key 一眼能看懂。
        Map<String, List<CrawlPageReservation>> byUserPlatform = reservations.stream()
                .collect(Collectors.groupingBy(r -> ledgerKey(r.getUserId(), r.getPlatform())));

        LocalDateTime now = LocalDateTime.now(properties.zoneId());
        List<BudgetReconcileMismatch> mismatches = new ArrayList<>();

        for (CrawlDailyBudget row : rows) {
            Long userId = row.getUserId() == null ? 0L : row.getUserId();
            String platform = Platforms.normalize(row.getPlatform());
            List<CrawlPageReservation> userRes = byUserPlatform.getOrDefault(
                    ledgerKey(userId, platform), List.of());

            int expectedList = 0;
            int expectedDetail = 0;
            int stuck = 0;
            for (CrawlPageReservation r : userRes) {
                int reservedList = nz(r.getListPagesReserved());
                int reservedDetail = nz(r.getDetailPagesReserved());
                int usedList = nz(r.getListPagesUsed());
                int usedDetail = nz(r.getDetailPagesUsed());
                if (CrawlPageReservation.STATUS_SETTLED == nz(r.getStatus())) {
                    // 已结算：账本应记实际用量。
                    expectedList += usedList;
                    expectedDetail += usedDetail;
                } else {
                    // 未结算（预占中 / 未上报）：额度冻结在预占单上，账本记全额预占量。
                    expectedList += reservedList;
                    expectedDetail += reservedDetail;
                    if (CrawlPageReservation.STATUS_RESERVED == nz(r.getStatus())
                            && r.getCreatedAt() != null
                            && r.getCreatedAt().isBefore(now.minusMinutes(STUCK_THRESHOLD_MINUTES))) {
                        stuck++;
                    }
                }
            }

            int actualList = nz(row.getListPagesUsed());
            int actualDetail = nz(row.getDetailPagesUsed());

            if (expectedList != actualList || expectedDetail != actualDetail || stuck > 0) {
                BudgetReconcileMismatch m = new BudgetReconcileMismatch();
                m.setUserId(userId);
                m.setBudgetDate(date);
                m.setPlatform(platform);
                m.setListPagesExpected(expectedList);
                m.setListPagesActual(actualList);
                m.setDetailPagesExpected(expectedDetail);
                m.setDetailPagesActual(actualDetail);
                m.setStuckReservations(stuck);

                List<String> reasons = new ArrayList<>();
                if (expectedList != actualList) {
                    reasons.add("列表页 预期 " + expectedList + " / 实际 " + actualList);
                }
                if (expectedDetail != actualDetail) {
                    reasons.add("详情页 预期 " + expectedDetail + " / 实际 " + actualDetail);
                }
                if (stuck > 0) {
                    reasons.add(stuck + " 张预占单悬挂超过 " + STUCK_THRESHOLD_MINUTES
                            + " 分钟未结算（额度被冻结，永远退不回）");
                }
                m.setReason(String.join("；", reasons));

                mismatches.add(m);
                // 核心产物：发现差集必须打 WARN，额度账本最怕慢慢漂。
                log.warn("[T168][对账] 额度账本漂移：user={}, date={}, platform={} → {}",
                        userId, date, platform, m.getReason());
            }
        }

        if (mismatches.isEmpty()) {
            log.info("[T168][对账] date={} 额度账本一致，无漂移（共核对 {} 行账本 / {} 张预占单）",
                    date, rows.size(), reservations.size());
        } else {
            log.warn("[T168][对账] date={} 发现 {} 处漂移", date, mismatches.size());
        }
        return mismatches;
    }

    // ---------- 内部 ----------

    /**
     * 拒绝文案：必须带数字<b>和平台名</b>（工单原文示例：{@code 今日【猎聘】详情页已用 300/300，本次需要 10 页…}）。
     *
     * <p>格式的四个要素，每一个都在解决一个具体问题：
     * ① <b>平台名</b>——分平台之后"今日详情页已用 150/150"是歧义话，是哪个平台满了？
     *    不加这一项，用户只会去调另一个平台的参数；
     * ② "已用/上限"——一眼看出差多少；
     * ③ "本次需要"——知道砍到多少条能过；
     * ④ 下一步动作——而不是让用户自己猜。
     */
    private static String refusal(String platform, String label, int used, int limit, int need) {
        int remaining = Math.max(0, limit - used);
        return "今日【" + Platforms.displayName(platform) + "】" + label + "已用 " + used + "/" + limit
                + "，本次需要 " + need + " 页，请明天再试或减少条数"
                + "（当前剩余 " + remaining + " 页）";
    }

    /**
     * 把某一日某平台的"剩余额度"填进响应（只读，不加锁）。
     *
     * <p>只用于「幂等重放」这种不需要精确一致性的场景：真正的结算路径是在持有行锁的
     * 事务里算的，这里再锁一次没有意义，反而会拉长事务。
     */
    private void fillRemaining(SettleResponse response, Long userId, LocalDate date, String platform) {
        CrawlDailyBudget row = budgetMapper.selectByUserAndDate(userId == null ? 0L : userId, date, platform);
        int listUsed = row == null ? 0 : nz(row.getListPagesUsed());
        int detailUsed = row == null ? 0 : nz(row.getDetailPagesUsed());
        response.setListPagesRemaining(Math.max(0, properties.listLimitOf(platform) - listUsed));
        response.setDetailPagesRemaining(Math.max(0, properties.detailLimitOf(platform) - detailUsed));
    }

    /** 账本与预占单共用的聚合 key：user + platform（date 已在查询里过滤过）。 */
    private static String ledgerKey(Long userId, String platform) {
        return (userId == null ? 0L : userId) + "|" + Platforms.normalize(platform);
    }

    private SettleResponse view(CrawlPageReservation reservation) {
        SettleResponse response = new SettleResponse();
        response.setReservationId(reservation.getReservationId());
        response.setPlatform(Platforms.normalize(reservation.getPlatform()));
        response.setStatus(nz(reservation.getStatus()));
        response.setListPagesReserved(nz(reservation.getListPagesReserved()));
        response.setDetailPagesReserved(nz(reservation.getDetailPagesReserved()));
        response.setListPagesUsed(nz(reservation.getListPagesUsed()));
        response.setDetailPagesUsed(nz(reservation.getDetailPagesUsed()));
        response.setAlreadySettled(false);
        return response;
    }

    private static int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
