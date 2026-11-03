package com.smartrecruit.job.budget;

import com.smartrecruit.job.budget.dto.BudgetOverview;
import com.smartrecruit.job.budget.dto.BudgetSnapshot;
import com.smartrecruit.job.budget.dto.ReserveRequest;
import com.smartrecruit.job.budget.dto.ReserveResponse;
import com.smartrecruit.job.budget.dto.SettleResponse;
import com.smartrecruit.job.budget.impl.CrawlBudgetServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T168 单测：<b>额度按平台分开</b>之后的五条硬规则。
 *
 * <h3>为什么这组用例值得单独一个类</h3>
 * T147 那组验的是"预占/结算的规则"，与平台无关。这一组验的是<b>平台维度本身</b>：
 * 上限来自哪个配置、账记到哪一行、文案里有没有平台名、旧字段还在不在。
 * 两件事混在一个类里，将来挂了一条用例就要先分辨"是规则坏了还是分账坏了"。
 *
 * <h3>为什么不在这里验"真库上 bos 用满不挡 zhilian"</h3>
 * 那是 DB 层面的事实（唯一键 + 三行独立 + 行锁范围），mock 验不出来 ——
 * 它由 {@code CrawlBudgetPlatformIsolationT168Test} 用真库证明。
 * 这里只钉住"逻辑上读的是哪一行、按哪个上限判"。
 */
@ExtendWith(MockitoExtension.class)
class CrawlBudgetT168PlatformTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate TODAY = LocalDate.now(ZONE);

    @Mock
    private CrawlDailyBudgetMapper budgetMapper;

    @Mock
    private CrawlPageReservationMapper reservationMapper;

    private CrawlBudgetProperties properties;
    private CrawlBudgetServiceImpl service;

    @BeforeEach
    void setUp() {
        properties = new CrawlBudgetProperties();
        properties.setEnabled(true);
        // 旧键：兜底值（= BOSS 口径）
        properties.setListPagesPerDay(60);
        properties.setDetailPagesPerDay(150);
        properties.setZone("Asia/Shanghai");
        // 工单给的三档
        properties.getPlatforms().put("boss", new CrawlBudgetProperties.PlatformQuota(60, 150));
        properties.getPlatforms().put("liepin", new CrawlBudgetProperties.PlatformQuota(120, 300));
        properties.getPlatforms().put("zhilian", new CrawlBudgetProperties.PlatformQuota(120, 150));
        service = new CrawlBudgetServiceImpl(budgetMapper, reservationMapper, properties);
    }

    // ---------- 用例 1：三平台互不影响（逻辑层） ----------

    @Test
    @DisplayName("用例1 关键断言：BOSS 详情用满 150/150 不影响智联 —— 智联按自己的行和自己的上限放行")
    void bossFullDoesNotBlockZhilian() {
        // BOSS 那本账满了
        when(budgetMapper.selectForUpdate(7L, TODAY, "boss"))
                .thenReturn(row(464L, 7L, "boss", 37, 150));
        // 智联那本账还是空的（同一用户、同一天、另一行）
        when(budgetMapper.selectForUpdate(7L, TODAY, "zhilian"))
                .thenReturn(row(465L, 7L, "zhilian", 0, 0));

        // 先撞 BOSS：必然被拒
        BudgetRefusedException bossRefusal = assertThrows(BudgetRefusedException.class,
                () -> service.reserve(request(7L, "boss", 0, 1)));
        assertTrue(bossRefusal.getMessage().contains("今日【BOSS直聘】详情页已用 150/150"),
                "BOSS 的拒绝文案要带平台名与数字：实际 " + bossRefusal.getMessage());

        // 再要智联：**必须成功** —— 这就是"三平台互不影响"的可执行定义
        ReserveResponse zhilian = service.reserve(request(7L, "zhilian", 0, 100));

        assertEquals("zhilian", zhilian.getPlatform());
        assertEquals(150, zhilian.getDetailPagesLimit(), "智联的详情上限应是它自己那档 150");
        assertEquals(50, zhilian.getDetailPagesRemaining());
        // 扣的是智联那一行（id 不同），不是 BOSS 那一行
        verify(budgetMapper).increase(465L, 0, 100);
        verify(budgetMapper, never()).increase(eq(464L), anyInt(), anyInt());
    }

    // ---------- 用例 2：上限来自各平台自己的配置 ----------

    @Test
    @DisplayName("用例2 猎聘 300 能过、智联 300 不行：上限取自 crawl.budget.platforms.{platform}")
    void limitsComeFromPerPlatformConfig() {
        when(budgetMapper.selectForUpdate(7L, TODAY, "liepin")).thenReturn(row(1L, 7L, "liepin", 0, 0));
        when(budgetMapper.selectForUpdate(7L, TODAY, "zhilian")).thenReturn(row(2L, 7L, "zhilian", 0, 0));

        // 猎聘：300 页刚好等于上限，放行
        ReserveResponse liepin = service.reserve(request(7L, "liepin", 0, 300));
        assertEquals(0, liepin.getDetailPagesRemaining(), "猎聘 300/300 应刚好用满");

        // 智联：同样是 300，上限只有 150 → 拒绝（同一个数、不同平台、不同结论）
        BudgetRefusedException e = assertThrows(BudgetRefusedException.class,
                () -> service.reserve(request(7L, "zhilian", 0, 300)));
        assertTrue(e.getMessage().contains("今日【智联招聘】详情页已用 0/150"),
                "智联的上限应是 150：实际 " + e.getMessage());
    }

    // ---------- 用例 3：超限文案带平台名（工单原文形状） ----------

    @Test
    @DisplayName("用例3 超限文案：今日【猎聘】详情页已用 300/300，本次需要 10 页…")
    void refusalMessageNamesPlatform() {
        when(budgetMapper.selectForUpdate(7L, TODAY, "liepin")).thenReturn(row(1L, 7L, "liepin", 100, 300));

        BudgetRefusedException e = assertThrows(BudgetRefusedException.class,
                () -> service.reserve(request(7L, "liepin", 0, 10)));

        assertEquals(BudgetRefusedException.DAILY_LIMIT, e.getCode());
        String msg = e.getMessage();
        // 工单原文：今日【猎聘】详情页已用 300/300，本次需要 10 页…
        assertTrue(msg.startsWith("今日【猎聘】详情页已用 300/300，本次需要 10 页"),
                "文案形状要按工单原文：实际 " + msg);
        assertTrue(msg.contains("请明天再试或减少条数"), "要给出下一步动作：实际 " + msg);
        // 拒绝时一分不扣、不留半张单
        verify(budgetMapper, never()).increase(anyLong(), anyInt(), anyInt());
        verify(reservationMapper, never()).insert(any(CrawlPageReservation.class));
    }

    // ---------- 用例 4：别名归一（zhipin → boss） ----------

    @Test
    @DisplayName("用例4 采集端的 zhipin 归一成 boss：账本行、预占单、响应三处都只能是 boss")
    void zhipinAliasNormalizedToBoss() {
        when(budgetMapper.selectForUpdate(7L, TODAY, "boss")).thenReturn(row(9L, 7L, "boss", 0, 0));

        ReserveResponse response = service.reserve(request(7L, "zhipin", 1, 0));

        // 关键：查的是 boss 那一行，写进预占单的也是 boss —— 否则同一平台会分裂成两本账
        verify(budgetMapper).ensureRow(7L, TODAY, "boss");
        verify(budgetMapper).selectForUpdate(7L, TODAY, "boss");
        ArgumentCaptor<CrawlPageReservation> saved = ArgumentCaptor.forClass(CrawlPageReservation.class);
        verify(reservationMapper).insert(saved.capture());
        assertEquals("boss", saved.getValue().getPlatform());
        assertEquals("boss", response.getPlatform());
    }

    // ---------- 用例 5：接口形状（数组 + 旧字段） ----------

    @Test
    @DisplayName("用例5 overview：platforms 数组三条（boss/liepin/zhilian），顶层旧字段取 boss")
    void overviewKeepsLegacyFieldsAndAddsArray() {
        when(budgetMapper.selectByUserAndDate(7L, TODAY, "boss")).thenReturn(row(10L, 7L, "boss", 37, 150));
        when(budgetMapper.selectByUserAndDate(7L, TODAY, "liepin")).thenReturn(row(11L, 7L, "liepin", 100, 200));
        when(budgetMapper.selectByUserAndDate(7L, TODAY, "zhilian")).thenReturn(row(12L, 7L, "zhilian", 0, 0));

        BudgetOverview overview = service.overview(7L);

        List<BudgetSnapshot> platforms = overview.getPlatforms();
        assertEquals(3, platforms.size(), "三个平台各一条");
        assertEquals(List.of("boss", "liepin", "zhilian"),
                platforms.stream().map(BudgetSnapshot::getPlatform).toList(),
                "顺序必须固定，否则前端额度条会跳来跳去");
        assertEquals("BOSS直聘", platforms.get(0).getPlatformLabel());

        // 旧字段仍在，且 = boss 那一份（改造前那个池子主要是 BOSS 在花）
        assertEquals("boss", overview.getPlatform(), "顶层字段要显式说明自己取的是 boss");
        assertEquals(60, overview.getListPagesLimit());
        assertEquals(150, overview.getDetailPagesLimit());
        assertEquals(37, overview.getListPagesUsed());
        assertEquals(150, overview.getDetailPagesUsed());
        assertEquals(23, overview.getListPagesRemaining());
        assertEquals(0, overview.getDetailPagesRemaining());

        // 各平台的上限确实不同
        assertEquals(300, platforms.get(1).getDetailPagesLimit());
        assertEquals(120, platforms.get(2).getListPagesLimit());
    }

    // ---------- 用例 6：结算退回预占单自己的平台 ----------

    @Test
    @DisplayName("用例6 结算：猎聘的单退到猎聘那一行，剩余额度按猎聘的 300 算（不是 BOSS 的 150）")
    void finishRefundsToReservationPlatform() {
        CrawlPageReservation reservation = new CrawlPageReservation();
        reservation.setReservationId("r-liepin");
        reservation.setUserId(7L);
        reservation.setBudgetDate(TODAY);
        reservation.setPlatform("liepin");
        reservation.setListPagesReserved(0);
        reservation.setDetailPagesReserved(10);
        reservation.setListPagesUsed(0);
        reservation.setDetailPagesUsed(0);
        reservation.setStatus(CrawlPageReservation.STATUS_RESERVED);
        when(reservationMapper.selectForUpdate("r-liepin")).thenReturn(reservation);
        // 账本此时还是**退款前**的样子：预占即扣减，所以 detail_used 记的是全额预占 10。
        // 退 6 之后应剩 4 已用 → 剩余 = 300 - 4 = 296（按猎聘的上限，不是 BOSS 的 150）。
        when(budgetMapper.selectForUpdate(7L, TODAY, "liepin")).thenReturn(row(11L, 7L, "liepin", 0, 10));

        SettleResponse response = service.finish("r-liepin", 0, 4);

        assertEquals("liepin", response.getPlatform());
        assertEquals(6, response.getDetailPagesRefunded());
        // 退到猎聘那一行（id 11），不是 boss 那一行
        verify(budgetMapper).ensureRow(7L, TODAY, "liepin");
        verify(budgetMapper).decrease(11L, 0, 6);
        assertEquals(296, response.getDetailPagesRemaining());
    }

    // ---------- 用例 7：缺平台配置时回落旧键 ----------

    @Test
    @DisplayName("用例7 某平台没单独配 → 回落旧键（list/detail-pages-per-day），不变成 0 额度")
    void missingPlatformFallsBackToLegacyKeys() {
        properties.getPlatforms().remove("zhilian");

        assertEquals(60, properties.listLimitOf("zhilian"));
        assertEquals(150, properties.detailLimitOf("zhilian"));
        // 显式配 0 才是"停采"，不能和"没配"混为一谈
        properties.getPlatforms().put("zhilian", new CrawlBudgetProperties.PlatformQuota(0, 0));
        assertEquals(0, properties.detailLimitOf("zhilian"));
    }

    // ---------- 辅助 ----------

    private static ReserveRequest request(Long userId, String platform, int listPages, int detailPages) {
        ReserveRequest request = new ReserveRequest();
        request.setUserId(userId);
        request.setPlatform(platform);
        request.setListPages(listPages);
        request.setDetailPages(detailPages);
        request.setPurpose("backfill");
        return request;
    }

    private static CrawlDailyBudget row(Long id, Long userId, String platform, int listUsed, int detailUsed) {
        CrawlDailyBudget row = new CrawlDailyBudget();
        row.setId(id);
        row.setUserId(userId);
        row.setBudgetDate(TODAY);
        row.setPlatform(platform);
        row.setListPagesUsed(listUsed);
        row.setDetailPagesUsed(detailUsed);
        return row;
    }
}
