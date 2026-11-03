package com.smartrecruit.job.budget;

import com.smartrecruit.job.budget.dto.ReserveRequest;
import com.smartrecruit.job.budget.impl.CrawlBudgetServiceImpl;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T147 并发验收：<b>两个线程同时抢同一行额度，只有一个能成功</b>。
 *
 * <h3>为什么这个用例必须用真库</h3>
 * 它验的不是"判断写得对不对"（那在 {@code CrawlBudgetT147Test} 里用 mock 验），
 * 而是 <b>InnoDB 的行锁在我的 SQL 上到底有没有生效</b>：
 * <ul>
 *   <li>{@code SELECT ... FOR UPDATE} 是否真的锁住了 (user_id, budget_date) 那一行；</li>
 *   <li>两个事务是否<b>串行</b>读到"扣减后"的值，而不是都读到扣减前的值。</li>
 * </ul>
 * 这两件事在 H2 上、在 mock 上、在"把两条 SQL 顺序执行一遍"里都<b>验不出来</b> ——
 * 它们只在"两个真连接 + 真事务 + 真并发"下才成立。
 *
 * <h3>没有库时怎么办</h3>
 * {@link Assumptions#assumeTrue} 跳过（而不是失败）：{@code mvn test} 要能在
 * 没有 MySQL 的机器上跑绿。本机有库时它会<b>真的跑</b>，输出两张表的前后值。
 *
 * <h3>幂等</h3>
 * 固定测试用户 {@value #TEST_USER}，每个用例前后各清一次；
 * 不触碰任何真实用户的额度行。
 */
class CrawlBudgetConcurrencyT147Test {

    private static final String URL = System.getProperty("t147.db.url",
            "jdbc:mysql://localhost:3306/smart_resume?useSSL=false&serverTimezone=Asia/Shanghai&characterEncoding=utf8");
    private static final String USER = System.getProperty("t147.db.user", "root");
    private static final String PASSWORD = System.getProperty("t147.db.password", "123456");

    /** 专用于本用例的假用户 id，永远不会和真实 user 撞上。 */
    private static final long TEST_USER = 990_147L;

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate TODAY = LocalDate.now(ZONE);

    private SqlSessionFactory sessionFactory;
    private CrawlBudgetProperties properties;

    @BeforeEach
    void setUp() throws Exception {
        Assumptions.assumeTrue(canConnect(),
                "本机没有可用的 smart_resume 库，跳过真库并发用例（不影响 mvn test 绿）");
        cleanUp();

        UnpooledDataSource dataSource = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", URL, USER, PASSWORD);
        // 必须用 MyBatis-Plus 的 Configuration / Builder：BaseMapper 的 insert / updateById
        // 是 MP 在 addMapper 时**动态注入**的 MappedStatement，用原生 MyBatis 的 Configuration
        // 会得到 "Invalid bound statement (not found): ...insert"（这一步踩过）。
        MybatisConfiguration configuration = new MybatisConfiguration(
                new Environment("t147", new JdbcTransactionFactory(), dataSource));
        // 必须开：SELECT * 出来的 user_id / budget_date 要映射到 userId / budgetDate
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(CrawlDailyBudgetMapper.class);
        configuration.addMapper(CrawlPageReservationMapper.class);
        sessionFactory = new MybatisSqlSessionFactoryBuilder().build(configuration);

        properties = new CrawlBudgetProperties();
        properties.setEnabled(true);
        properties.setListPagesPerDay(60);
        properties.setDetailPagesPerDay(150);
        properties.setZone("Asia/Shanghai");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (sessionFactory != null) {
            cleanUp();
        }
    }

    // ---------- 口径 1：只剩 1 页，各要 1 页 ----------

    @Test
    @DisplayName("并发1 只剩 1 个详情页、两线程各要 1 页 → 恰好一个成功，账本落在 150/150")
    void onlyOneWinsWhenOnePageLeft() throws Exception {
        seed(0, 149);

        Outcome outcome = race(
                reserveRequest("backfill", 0, 1, "A"),
                reserveRequest("crawl", 0, 1, "B"));

        System.out.println("[T147并发1] 结果=" + outcome);
        assertEquals(1, outcome.successes(), "只剩 1 页时必须有且只有一个线程预占成功：" + outcome);
        assertEquals(1, outcome.refusals(), "另一个线程必须被拒绝（DAILY_LIMIT）");
        assertEquals(150, usedDetailPages(), "账本应正好用满 150");
        assertEquals(1, reservationCount(), "只有成功的那个线程留下预占单");
    }

    // ---------- 口径 2：各要 15 页，但只剩 5 页 ----------

    @Test
    @DisplayName("并发2 只剩 5 个详情页、两线程各要 15 页 → 两个都失败，账本不变")
    void bothFailWhenNeitherFits() throws Exception {
        seed(0, 145);

        Outcome outcome = race(
                reserveRequest("crawl", 0, 15, "A"),
                reserveRequest("crawl", 0, 15, "B"));

        System.out.println("[T147并发2] 结果=" + outcome);
        assertEquals(0, outcome.successes(), "15 > 剩余 5，两个都必须失败");
        assertEquals(2, outcome.refusals());
        assertTrue(outcome.messages().stream().allMatch(m -> m.contains("今日【BOSS直聘】详情页已用 145/150")),
                "拒绝文案必须带数字，实际：" + outcome.messages());
        assertEquals(145, usedDetailPages(), "两次都失败时账本一分不扣");
        assertEquals(0, reservationCount(), "失败不应留下预占单");
    }

    // ---------- 口径 3：回填与采集混跑，抢同一个计数器 ----------

    @Test
    @DisplayName("并发3 回填(3 页)与采集(3 页)混跑、只剩 3 页 → 只有一个成功，证明共用同一计数器")
    void backfillAndCrawlShareTheSameCounter() throws Exception {
        seed(0, 147);

        Outcome outcome = race(
                reserveRequest("backfill", 0, 3, "backfill-task"),
                reserveRequest("crawl", 3, 0, "crawl-task"));

        System.out.println("[T147并发3] 结果=" + outcome);
        // 一个抢详情、一个抢列表 —— 两个计数器互不影响，所以这里两个都该成功。
        // 真正的"共用同一计数器"要同类型才看得出来，所以补一组同类型竞争：
        assertEquals(2, outcome.successes(), "列表页与详情页是两个独立计数器，互不阻塞：" + outcome);

        seed(0, 147);
        cleanReservations();
        Outcome sameCounter = race(
                reserveRequest("backfill", 0, 3, "backfill-task"),
                reserveRequest("crawl", 0, 3, "crawl-task"));

        System.out.println("[T147并发3b] 结果=" + sameCounter);
        assertEquals(1, sameCounter.successes(), "同为详情页时，回填与采集抢的是同一个计数器");
        assertEquals(150, usedDetailPages());
    }

    // ---------- 竞态执行 ----------

    /**
     * 让两个"预占"在两个真连接上尽可能同时开始，返回成功/失败的计数。
     *
     * <p>{@link CountDownLatch} 的用法：先让两个线程都"准备就绪"，再一起放行 ——
     * 否则第一个线程可能整个跑完（提交了）第二个才开始，那就不叫并发，
     * 也测不出锁有没有用。
     */
    private Outcome race(ReserveRequest a, ReserveRequest b) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger refusals = new AtomicInteger();
        List<String> messages = java.util.Collections.synchronizedList(new ArrayList<>());

        List<Future<?>> futures = new ArrayList<>();
        for (ReserveRequest request : List.of(a, b)) {
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try (SqlSession session = sessionFactory.openSession(false)) {
                    CrawlBudgetService service = new CrawlBudgetServiceImpl(
                            session.getMapper(CrawlDailyBudgetMapper.class),
                            session.getMapper(CrawlPageReservationMapper.class),
                            properties);
                    try {
                        service.reserve(request);
                        session.commit();
                        successes.incrementAndGet();
                    } catch (BudgetRefusedException e) {
                        session.rollback();
                        refusals.incrementAndGet();
                        messages.add(e.getCode() + ": " + e.getMessage());
                    }
                } catch (Exception e) {
                    messages.add("异常: " + e);
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> future : futures) {
            future.get(20, TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        return new Outcome(successes.get(), refusals.get(), messages);
    }

    private record Outcome(int successes, int refusals, List<String> messages) {
    }

    // ---------- 直连 JDBC 的辅助（只用于造数/读回，不参与断言逻辑） ----------

    private boolean canConnect() {
        try (Connection ignored = DriverManager.getConnection(URL, USER, PASSWORD)) {
            return true;
        } catch (SQLException e) {
            System.out.println("[T147] 跳过真库用例：" + e.getMessage());
            return false;
        }
    }

    private void seed(int listUsed, int detailUsed) throws SQLException {
        try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD);
             PreparedStatement ps = connection.prepareStatement(
                     // T168：唯一键含 platform，造数必须显式写 'boss'；
                     // 不写也能跑（列默认就是 boss），但显式写出来才能证明
                     // "这次的 150 就是 BOSS 那一本账上的"。
                     "INSERT INTO crawl_daily_budget (user_id, budget_date, platform, list_pages_used, detail_pages_used) "
                             + "VALUES (?, ?, 'boss', ?, ?) "
                             + "ON DUPLICATE KEY UPDATE list_pages_used = ?, detail_pages_used = ?")) {
            ps.setLong(1, TEST_USER);
            ps.setDate(2, java.sql.Date.valueOf(TODAY));
            ps.setInt(3, listUsed);
            ps.setInt(4, detailUsed);
            ps.setInt(5, listUsed);
            ps.setInt(6, detailUsed);
            ps.executeUpdate();
        }
    }

    private int usedDetailPages() throws SQLException {
        try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD);
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT detail_pages_used FROM crawl_daily_budget WHERE user_id = ? AND budget_date = ? AND platform = 'boss'")) {
            ps.setLong(1, TEST_USER);
            ps.setDate(2, java.sql.Date.valueOf(TODAY));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        }
    }

    private int reservationCount() throws SQLException {
        try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD);
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT COUNT(*) FROM crawl_page_reservation WHERE user_id = ? AND budget_date = ?")) {
            ps.setLong(1, TEST_USER);
            ps.setDate(2, java.sql.Date.valueOf(TODAY));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private void cleanReservations() throws SQLException {
        try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM crawl_page_reservation WHERE user_id = " + TEST_USER);
        }
    }

    private void cleanUp() throws SQLException {
        try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM crawl_page_reservation WHERE user_id = " + TEST_USER);
            statement.executeUpdate("DELETE FROM crawl_daily_budget WHERE user_id = " + TEST_USER);
        }
    }

    private static ReserveRequest reserveRequest(String purpose, int listPages, int detailPages, String taskRef) {
        ReserveRequest request = new ReserveRequest();
        request.setUserId(TEST_USER);
        // T168：并发用例全部跑在 BOSS 那一本账上（"只剩 N 页"说的是 boss 的上限 150）。
        request.setPlatform("boss");
        request.setListPages(listPages);
        request.setDetailPages(detailPages);
        request.setPurpose(purpose);
        request.setTaskRef(taskRef);
        return request;
    }
}
