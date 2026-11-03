package com.smartrecruit.job.budget;

import com.smartrecruit.job.budget.dto.ReserveRequest;
import com.smartrecruit.job.budget.dto.ReserveResponse;
import com.smartrecruit.job.budget.impl.CrawlBudgetServiceImpl;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T168 真库验收：<b>三个平台各记一行，互不占用</b>。
 *
 * <h3>为什么这条必须用真库，mock 不算数</h3>
 * 要证明的是三件事，它们全都发生在 MySQL 里、而不是在 Java 逻辑里：
 * <ol>
 *   <li>唯一键 (user_id, budget_date, platform) 真的允许同一天同一个 user 存三行 —
 *       旧键 (user_id, budget_date) 下第二行会直接撞唯一键报错；</li>
 *   <li>{@code ensureRow} 的 ON DUPLICATE 按新键命中，三个平台各插各的；</li>
 *   <li>BOSS 那一行扣到 150/150 之后，智联/猎聘的预占<b>照样成功</b> ——
 *       这是"额度按平台分开"唯一有意义的验收口径。</li>
 * </ol>
 * mock 只能证明"代码按 platform 去查"，证不了"查出来的确实是另一行、而且那一行没被别人动过"。
 *
 * <h3>没有库时怎么办</h3>
 * {@link Assumptions#assumeTrue} 跳过（而不是失败）：{@code mvn test} 要能在没有 MySQL 的机器上跑绿。
 * 本机有库时它会<b>真的跑</b>，并把每个平台最终的账本打出来。
 *
 * <h3>幂等</h3>
 * 固定测试用户 {@value #TEST_USER}（与 T147 的 990147 不重叠），每个用例前后各清一次；
 * 不触碰任何真实用户的额度行，也不发任何平台请求（本用例只碰数据库）。
 */
class CrawlBudgetPlatformIsolationT168Test {

    private static final String URL = System.getProperty("t168.db.url",
            "jdbc:mysql://localhost:3306/smart_resume?useSSL=false&serverTimezone=Asia/Shanghai&characterEncoding=utf8");
    private static final String USER = System.getProperty("t168.db.user", "root");
    private static final String PASSWORD = System.getProperty("t168.db.password", "123456");

    /** 专用于本用例的假用户 id，永远不会和真实 user 撞上（也不能和 T147 的 990147 撞）。 */
    private static final long TEST_USER = 990_168L;

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate TODAY = LocalDate.now(ZONE);

    private SqlSessionFactory sessionFactory;
    private CrawlBudgetProperties properties;

    @BeforeEach
    void setUp() throws Exception {
        Assumptions.assumeTrue(canConnect(),
                "本机没有可用的 smart_resume 库，跳过真库隔离用例（不影响 mvn test 绿）");
        cleanUp();

        UnpooledDataSource dataSource = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", URL, USER, PASSWORD);
        // 与 T147 并发用例同一条理由：BaseMapper 的 insert/updateById 是 MP 在 addMapper 时
        // 动态注入的 MappedStatement，用原生 MyBatis 的 Configuration 会 "Invalid bound statement"。
        MybatisConfiguration configuration = new MybatisConfiguration(
                new Environment("t168", new JdbcTransactionFactory(), dataSource));
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(CrawlDailyBudgetMapper.class);
        configuration.addMapper(CrawlPageReservationMapper.class);
        sessionFactory = new MybatisSqlSessionFactoryBuilder().build(configuration);

        properties = new CrawlBudgetProperties();
        properties.setEnabled(true);
        properties.setListPagesPerDay(60);
        properties.setDetailPagesPerDay(150);
        properties.setZone("Asia/Shanghai");
        properties.getPlatforms().put("boss", new CrawlBudgetProperties.PlatformQuota(60, 150));
        properties.getPlatforms().put("liepin", new CrawlBudgetProperties.PlatformQuota(120, 300));
        properties.getPlatforms().put("zhilian", new CrawlBudgetProperties.PlatformQuota(120, 150));
    }

    @AfterEach
    void tearDown() throws Exception {
        if (sessionFactory != null) {
            cleanUp();
        }
    }

    // ---------- 关键断言：BOSS 用满不挡智联 ----------

    @Test
    @DisplayName("隔离1 BOSS 详情用满 150/150 后，智联/猎聘照常预占成功，且各自落在自己的行上")
    void bossFullDoesNotBlockOthers() throws Exception {
        // ① BOSS 打满：一次预占 150 条详情（正好等于它的上限）
        ReserveResponse bossFull = reserve("boss", 0, 150);
        assertEquals(150, bossFull.getDetailPagesReserved());
        assertEquals(0, bossFull.getDetailPagesRemaining(), "BOSS 应刚好用满");

        // ② BOSS 再要 1 条：拒绝，且文案带平台名（分账之后不写平台名就是歧义话）
        BudgetRefusedException refused = assertThrows(BudgetRefusedException.class,
                () -> reserve("boss", 0, 1));
        assertTrue(refused.getMessage().contains("今日【BOSS直聘】详情页已用 150/150"),
                "拒绝文案必须带平台名与数字，实际：" + refused.getMessage());

        // ③ 智联：同样的用户、同样的一天，**必须放行**
        ReserveResponse zhilian = reserve("zhilian", 0, 150);
        assertEquals(0, zhilian.getDetailPagesRemaining(), "智联用自己的 150 上限");
        assertEquals("zhilian", zhilian.getPlatform());

        // ④ 猎聘：120/300，直接打满 300
        ReserveResponse liepin = reserve("liepin", 120, 300);
        assertEquals(0, liepin.getDetailPagesRemaining());
        assertEquals(0, liepin.getListPagesRemaining());

        // ⑤ 三行独立：同一 (user, date) 下三条账本，各记各的
        Map<String, int[]> books = ledger();
        System.out.println("[T168隔离1] 三本账 = " + describe(books));
        assertEquals(3, books.size(), "应当有三行账本（boss/liepin/zhilian），实际：" + describe(books));
        assertEquals(150, books.get("boss")[1], "BOSS 详情 = 150（被智联/猎聘的预占改动过就是串账）");
        assertEquals(150, books.get("zhilian")[1], "智联详情 = 150");
        assertEquals(300, books.get("liepin")[1], "猎聘详情 = 300");
        assertEquals(120, books.get("liepin")[0], "猎聘列表 = 120");
        assertEquals(0, books.get("boss")[0], "BOSS 列表没被这次预占动过");
    }

    // ---------- 今晚场景重放 ----------

    @Test
    @DisplayName("隔离2 今晚场景重放：11 条智联(0 详情成本) + 10 条猎聘不再吃掉 BOSS 的额度")
    void replayTonightScenario() throws Exception {
        // 2026-11-03 晚上的真实发生（改造前，单本账）：
        //   智联 11 条任务 —— JD 走 raw_text 本地提取，详情 **0 页**；
        //   猎聘 10 条任务 —— 列表 100 页 + 详情若干，把 detail 花到 150/150 触顶；
        //   结果：BOSS 一条都跑不了。
        //
        // 按新口径重放（三个平台各一本账）：
        ReserveResponse zhilian = reserve("zhilian", 0, 1);      // 智联那批里只有 1 条需要打详情（其余走 raw_text）
        assertEquals("zhilian", zhilian.getPlatform());
        ReserveResponse liepin = reserve("liepin", 100, 150);     // 猎聘照旧花 100 页列表 + 150 条详情
        // 同一个"150 条详情"，在猎聘的 300 上限下只用掉一半 ——
        // 而改造前它会直接把 BOSS 那本 150 打满（这就是昨晚 boss 跑不动的原因）。
        assertEquals(150, liepin.getDetailPagesRemaining(), "猎聘按自己的 300 上限，还剩 150");

        // 关键结论：BOSS 的额度一分没动，整 150 还可用
        ReserveResponse boss = reserve("boss", 0, 150);
        assertEquals(150, boss.getDetailPagesReserved(), "重放后 BOSS 仍能跑满 150 条详情");
        assertEquals(0, boss.getDetailPagesRemaining());

        Map<String, int[]> books = ledger();
        System.out.println("[T168隔离2] 重放后三本账 = " + describe(books));
        assertEquals(3, books.size());
        assertEquals(150, books.get("boss")[1]);
        assertEquals(150, books.get("liepin")[1], "猎聘：150 详情（预占未结算时账上记全额）");
        assertEquals(1, books.get("zhilian")[1]);
    }

    // ---------- 单平台内仍然会触顶（分账不等于放开） ----------

    @Test
    @DisplayName("隔离3 分账不等于放开：猎聘自己也有上限，301 条照样被拒（文案带【猎聘】）")
    void eachPlatformStillHasItsOwnCeiling() throws Exception {
        reserve("liepin", 0, 300);

        BudgetRefusedException e = assertThrows(BudgetRefusedException.class,
                () -> reserve("liepin", 0, 1));
        assertTrue(e.getMessage().contains("今日【猎聘】详情页已用 300/300"),
                "猎聘自己的上限也必须拦住，实际：" + e.getMessage());
        // 而且 BOSS 不受影响
        assertEquals(150, reserve("boss", 0, 150).getDetailPagesReserved());
    }

    // ---------- 辅助 ----------

    /** 每一次预占用自己的 session + 提交，模拟"预占立刻落库"（REQUIRES_NEW 的语义）。 */
    private ReserveResponse reserve(String platform, int listPages, int detailPages) {
        try (SqlSession session = sessionFactory.openSession(false)) {
            CrawlBudgetService service = new CrawlBudgetServiceImpl(
                    session.getMapper(CrawlDailyBudgetMapper.class),
                    session.getMapper(CrawlPageReservationMapper.class),
                    properties);
            ReserveRequest request = new ReserveRequest();
            request.setUserId(TEST_USER);
            request.setPlatform(platform);
            request.setListPages(listPages);
            request.setDetailPages(detailPages);
            request.setPurpose("crawl");
            request.setTaskRef("t168-" + platform);
            try {
                ReserveResponse response = service.reserve(request);
                session.commit();
                return response;
            } catch (RuntimeException e) {
                session.rollback();
                throw e;
            }
        }
    }

    /** platform → [list_used, detail_used]（顺带把"到底有几行"读出来）。 */
    private Map<String, int[]> ledger() throws SQLException {
        Map<String, int[]> books = new LinkedHashMap<>();
        try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD);
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT platform, list_pages_used, detail_pages_used FROM crawl_daily_budget "
                             + "WHERE user_id = ? AND budget_date = ? ORDER BY platform")) {
            ps.setLong(1, TEST_USER);
            ps.setDate(2, java.sql.Date.valueOf(TODAY));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    books.put(rs.getString(1), new int[]{rs.getInt(2), rs.getInt(3)});
                }
            }
        }
        return books;
    }

    private static String describe(Map<String, int[]> books) {
        StringBuilder sb = new StringBuilder("{");
        books.forEach((k, v) -> sb.append(k).append("=列表").append(v[0]).append("/详情").append(v[1]).append("; "));
        return sb.append("}").toString();
    }

    private boolean canConnect() {
        try (Connection ignored = DriverManager.getConnection(URL, USER, PASSWORD)) {
            return true;
        } catch (SQLException e) {
            System.out.println("[T168] 跳过真库用例：" + e.getMessage());
            return false;
        }
    }

    private void cleanUp() throws SQLException {
        try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM crawl_page_reservation WHERE user_id = " + TEST_USER);
            statement.executeUpdate("DELETE FROM crawl_daily_budget WHERE user_id = " + TEST_USER);
        }
    }
}
