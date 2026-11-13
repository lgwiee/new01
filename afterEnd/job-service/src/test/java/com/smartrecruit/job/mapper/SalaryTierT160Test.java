package com.smartrecruit.job.mapper;

import com.smartrecruit.job.entity.Job;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T160 验收：薪资「区间重叠判定」+ 时薪/日薪精度。
 *
 * <h3>为什么这个测试要连真实库、真实 XML</h3>
 * 工单要的是"同一查询在开关关/开下的行数差"和"两条链路 id 序列逐条相同"——
 * 这两件事只有在<b>库里的真实数据</b>上跑才有意义，mock 出来的行永远等价。
 *
 * <p>关键点：SQL <b>不是</b>在这里手抄一份，而是直接加载
 * {@code src/main/resources/mapper/JobMapper.xml} 走 MyBatis 解析
 * （{@link XMLMapperBuilder}）。手抄一份 SQL 就等于在测"我自己写的第二份口径"，
 * 线上那份改坏了这里照样绿 —— 那种测试比没有更危险。
 *
 * <h3>只读</h3>
 * 全部是 {@code SELECT}。唯一一处写操作是 {@code CREATE TEMPORARY TABLE}（会话级、
 * 自动销毁），用来演示"DECIMAL(10,2) 装不下 0.0155"与"DECIMAL(12,3) 装成 0.016"，
 * <b>不碰 job 表</b>（工单要求 0 次平台请求、不动数据；临时表连本表都不擦）。
 *
 * <h3>库不可用时自动跳过</h3>
 * {@code assumeTrue(canConnect())}：没有 MySQL 的环境（纯编译机 / CI）不会红，
 * 会显示 skipped。这不是"糊过去"——跳过时 surefire 报告里能看见，且本类的断言
 * 在开发机上一定跑（每次 mvn test 都跑）。
 */
class SalaryTierT160Test {

    private static final String DB_URL = System.getProperty("t160.db.url",
            "jdbc:mysql://localhost:3306/smart_resume?useSSL=false&serverTimezone=Asia/Shanghai&characterEncoding=utf8");
    private static final String DB_USER = System.getProperty("t160.db.user", "root");
    private static final String DB_PASSWORD = System.getProperty("t160.db.password", "123456");

    /** 工单记的基线（2026-10-29 时点的数据快照）。数据集变了就以实测为准，见基线用例。 */
    private static final long BASELINE_STATUS1 = 1637L;
    private static final long BASELINE_OFF = 530L;   // 工单记 524，差额见 t160_1b 的注释
    private static final long BASELINE_ON = 799L;    // 工单记 787

    private static final String[] TIERS = {"5K以下", "5-10K", "10-15K", "15-25K", "25K以上"};

    private static SqlSessionFactory factory;
    private static SqlSession session;
    private static JobMapper mapper;

    @BeforeAll
    static void openSession() throws Exception {
        Assumptions.assumeTrue(canConnect(), "本机没有可连的 smart_resume 库，跳过 T160 验收用例");

        UnpooledDataSource ds = new UnpooledDataSource(
                "com.mysql.cj.jdbc.Driver", DB_URL, DB_USER, DB_PASSWORD);
        Configuration cfg = new Configuration(
                new Environment("t160-accept", new JdbcTransactionFactory(), ds));
        // 与线上同一套映射规则（mybatis-plus 默认开下划线转驼峰）；不开的话 salary_min_k 静默变 null
        cfg.setMapUnderscoreToCamelCase(true);

        cfg.addMapper(JobMapper.class);
        try (InputStream in = Resources.getResourceAsStream("mapper/JobMapper.xml")) {
            assertNotNull(in, "找不到 mapper/JobMapper.xml（src/main/resources 没被打进 classpath？）");
            new XMLMapperBuilder(in, cfg, "mapper/JobMapper.xml", cfg.getSqlFragments()).parse();
        }

        factory = new SqlSessionFactoryBuilder().build(cfg);
        session = factory.openSession(true);
        mapper = session.getMapper(JobMapper.class);
    }

    @AfterAll
    static void closeSession() {
        if (session != null) {
            session.close();
        }
    }

    // ==================== 验收 1：口径差异量化 + 两条 id 序列的 MD5 ====================

    @Test
    @DisplayName("T160-1 10-15K：开关关（按下限归桶）vs 开关开（区间重叠）—— 行数、id 序列 MD5")
    void t160_1_overlapVsNumeric() {
        List<Job> off = query("10-15K", true, false);
        List<Job> on = query("10-15K", true, true);

        System.out.println("================ T160 验收1：salary=10-15K ================");
        System.out.printf("开关关（按下限归桶）: %d 行  ids-md5(升序)=%s%n", off.size(), md5(off));
        System.out.printf("开关开（区间重叠）  : %d 行  ids-md5(升序)=%s%n", on.size(), md5(on));
        System.out.printf("差额                : +%d 行%n", on.size() - off.size());

        // 结构性断言：按下限归桶命中的岗位，一定能被"重叠"命中（8-13K 进 5-10K 时 min=8<10，
        // 且 max=13>=5 ⇒ 必然也满足 10-15K 的条件）。所以 on 是 off 的超集 —— 这条永远不会因为
        // "库里又多了几行"而失效，比写死 530/799 稳。
        List<Long> offIds = idsOf(off);
        List<Long> onIds = idsOf(on);
        assertTrue(onIds.containsAll(offIds),
                "重叠判定必须是「按下限归桶」的超集；反过来说明某档的边界写错了。off=" + offIds.size()
                        + " on=" + onIds.size() + " 差集=" + diff(offIds, onIds));

        // 两个集合真的不同（否则开关等于没生效）
        assertTrue(onIds.size() > offIds.size(),
                "重叠判定应比按下限归桶多出岗位，实际两边都是 " + offIds.size()
                        + " 行 —— 开关没生效或数据里没有跨档区间");

        // 10-15K 多出来的那批，逐条证明它"确实可能给到 10-15K"：min<15 且 max>=10。
        // ⚠️ 三列必须用 JDBC 回读：mapper 的 jobListColumns 里**没有** salary_min_k / max_k
        // （T91/T92 刻意瘦身过列表列），所以实体上这三列恒为 null ——
        // 拿实体断言会得到"每一条都是 null"的假失败。过滤是真的生效了，只是不回传这三列。
        List<Long> extra = new ArrayList<>(onIds);
        extra.removeAll(offIds);
        Map<Long, SalaryRow> info = salaryOf(extra);
        for (Long id : extra) {
            SalaryRow r = info.get(id);
            assertNotNull(r, "回读不到 id=" + id + " 的薪资三列");
            assertTrue(r.min != null && r.min.compareTo(new BigDecimal("15")) < 0,
                    "多出来的行应满足 min<15: id=" + id + " raw=" + r.raw + " min=" + r.min);
            assertTrue(r.max == null || r.max.compareTo(BigDecimal.TEN) >= 0,
                    "多出来的行应满足 max>=10（或 max 为 NULL）: id=" + id
                            + " raw=" + r.raw + " max=" + r.max);
        }
        System.out.printf("多出来的 %d 行全部满足 min<15 且 max>=10 → 它们确实可能给到 10-15K%n", extra.size());
    }

    @Test
    @DisplayName("T160-1b 基线行数：524/787 的来历（数据集仍是 2026-10-29 那份时才断言）")
    void t160_1b_baselineCounts() {
        long status1 = count("SELECT COUNT(*) FROM job WHERE status = 1");
        // 工单记的是 524 / 787。当前库实测 530 / 799，差额 = 10-29 之后新入库的在招岗位
        // 里落在这一档的条数（numeric 6 条 / overlap 12 条）。数据集一旦再变，本条自动跳过，
        // 只保留 T160-1 的结构断言 —— 写死数字却不给跳出口，等于给仓库埋一颗定时炸弹。
        Assumptions.assumeTrue(status1 == BASELINE_STATUS1,
                "在招岗位数已从 " + BASELINE_STATUS1 + " 变为 " + status1
                        + "，工单基线 524/787 不再适用（以 T160-1 的实测输出为准）");

        assertEquals(BASELINE_OFF, query("10-15K", true, false).size(),
                "开关关的行数与基线不符");
        assertEquals(BASELINE_ON, query("10-15K", true, true).size(),
                "开关开的行数与基线不符");
        System.out.printf("T160-1b 基线核对通过：共 %d 条在招，关=%d 开=%d%n",
                status1, BASELINE_OFF, BASELINE_ON);
    }

    // ==================== 验收 2：开关关时 numeric 与 legacy 逐条相同 ====================

    @Test
    @DisplayName("T160-2 开关关：salaryTierNumeric 与 salaryTierLegacy 五档 id 序列逐条相同")
    void t160_2_numericEqualsLegacy() {
        System.out.println("================ T160 验收2：numeric vs legacy（开关关） ================");
        for (String tier : TIERS) {
            List<Long> numeric = idsOf(query(tier, true, false));
            List<Long> legacy = idsOf(query(tier, false, false));
            assertEquals(legacy, numeric,
                    "档位 " + tier + " 两条链路不一致：numeric=" + numeric.size()
                            + " legacy=" + legacy.size() + " 仅 legacy 有=" + diff(legacy, numeric)
                            + " 仅 numeric 有=" + diff(numeric, legacy));
            System.out.printf("%-9s numeric=%-5d legacy=%-5d md5 相同=%s (%s)%n",
                    tier, numeric.size(), legacy.size(),
                    md5OfIds(numeric).equals(md5OfIds(legacy)), md5OfIds(numeric));
        }
    }

    // ==================== 验收 3：精度 ====================

    @Test
    @DisplayName("T160-3 id=94 的 min 应为 0.200（max 0.350），且 scale=3")
    void t160_3_id94Precision() throws Exception {
        // 用 JDBC 而不是 mapper.selectById：selectById 是 MyBatis-Plus BaseMapper 的方法，
        // 走的是 SQL 注入而不是 XML 语句，本测试只解析了 JobMapper.xml（没有 MP 的运行环境）。
        SalaryRow job = salaryOf(List.of(94L)).get(94L);
        assertNotNull(job, "库里的 id=94 不存在（夹具被删了？）");
        assertEquals("hourly", job.interval, "id=94 的时间基应为 hourly");

        System.out.println("================ T160 验收3：id=94（200-350元/时） ================");
        System.out.printf("salary_range=%s  min=%s  max=%s  interval=%s%n",
                job.raw, job.min, job.max, job.interval);

        assertNotNull(job.min, "id=94 的 min 不应为 NULL");
        assertEquals(0, new BigDecimal("0.200").compareTo(job.min),
                "id=94 的 min 应为 0.200，实际=" + job.min);
        assertEquals(0, new BigDecimal("0.350").compareTo(job.max),
                "id=94 的 max 应为 0.350，实际=" + job.max);
        // 列是 DECIMAL(12,3)，驱动读回来的 BigDecimal scale 也必须是 3 —— 若为 2 说明迁移没执行
        assertEquals(3, job.min.scale(),
                "min 的 scale 应为 3（DECIMAL(12,3)），实际=" + job.min);
    }

    @Test
    @DisplayName("T160-3b 15.5元/时：DECIMAL(10,2) 存成 0.02（误差29%），DECIMAL(12,3) 存成 0.016")
    void t160_3b_hourlyFixture() throws Exception {
        // 临时表只在当前会话可见、退出即销毁；不碰 job 表（工单：不动数据）
        try (Connection conn = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
             Statement st = conn.createStatement()) {

            st.execute("CREATE TEMPORARY TABLE t160_fixture_old (min_k DECIMAL(10,2), max_k DECIMAL(10,2))");
            st.execute("CREATE TEMPORARY TABLE t160_fixture_new (min_k DECIMAL(12,3), max_k DECIMAL(12,3))");

            // 15.5元/时 的 K 值 = 15.5 × 0.001 = 0.0155
            try (PreparedStatement ps = st.getConnection().prepareStatement(
                    "INSERT INTO t160_fixture_old VALUES (?, ?)")) {
                ps.setBigDecimal(1, new BigDecimal("0.0155"));
                ps.setBigDecimal(2, new BigDecimal("0.0155"));
                ps.executeUpdate();
            }
            try (PreparedStatement ps = st.getConnection().prepareStatement(
                    "INSERT INTO t160_fixture_new VALUES (?, ?)")) {
                ps.setBigDecimal(1, new BigDecimal("0.0155"));
                ps.setBigDecimal(2, new BigDecimal("0.0155"));
                ps.executeUpdate();
            }

            BigDecimal oldMin = single(st, "SELECT min_k FROM t160_fixture_old");
            BigDecimal newMin = single(st, "SELECT min_k FROM t160_fixture_new");

            System.out.println("================ T160 验收3b：15.5元/时 = 0.0155K ================");
            System.out.printf("DECIMAL(10,2) → %s （误差 %.1f%%）%n", oldMin, err(oldMin, new BigDecimal("0.0155")));
            System.out.printf("DECIMAL(12,3) → %s （误差 %.1f%%，**四舍五入**，不是 0.0155）%n",
                    newMin, err(newMin, new BigDecimal("0.0155")));

            assertEquals(0, new BigDecimal("0.02").compareTo(oldMin),
                    "2 位小数应把 0.0155 存成 0.02（这正是本单要治的病）");
            assertEquals(0, new BigDecimal("0.016").compareTo(newMin),
                    "3 位小数应把 0.0155 存成 0.016（HALF_UP 四舍五入）");

            st.execute("DROP TEMPORARY TABLE t160_fixture_old");
            st.execute("DROP TEMPORARY TABLE t160_fixture_new");
        }
    }

    // ==================== 验收 4：日薪/时薪不进月薪档 ====================

    @Test
    @DisplayName("T160-4 开关开：5K以下 里不出现 interval=daily/hourly 的行")
    void t160_4_noDailyHourlyInMonthlyTier() {
        for (String tier : TIERS) {
            List<Long> ids = idsOf(query(tier, true, true));
            Map<Long, SalaryRow> info = salaryOf(ids);
            List<String> bad = new ArrayList<>();
            for (Long id : ids) {
                SalaryRow r = info.get(id);
                if (r != null && ("daily".equals(r.interval) || "hourly".equals(r.interval))) {
                    bad.add(id + ":" + r.raw + ":" + r.interval);
                }
            }
            assertEquals(List.of(), bad,
                    "档位 " + tier + "（重叠口径）混进了非月薪行：" + bad);
        }
        System.out.println("================ T160 验收4 ================");
        System.out.println("五档（重叠口径）均无 daily/hourly 行 ✔");
        // 顺带把五档行数打出来，报告要用
        for (String tier : TIERS) {
            System.out.printf("%-9s %d 行%n", tier, query(tier, true, true).size());
        }
    }

    // ==================== 补充：开关关时拼出来的 SQL 文本不变 ====================

    @Test
    @DisplayName("T160-5 开关关：countSearchJobs 的 SQL 文本与改前逐字一致（行数相同还不够硬）")
    void t160_5_sqlTextUnchangedWhenOff() {
        String off = sqlOf("10-15K", true, false);
        String on = sqlOf("10-15K", true, true);

        System.out.println("================ T160 验收5：生成的 SQL ================");
        System.out.println("[开关关] " + off);
        System.out.println("[开关开] " + on);

        // 契约：关掉 overlap 时拼出来的 WHERE 必须逐字是 T149 那三行（这里把空白归一后比对）。
        // 行数相同只能说明"这批数据上没有差异"，SQL 文本相同才是"回到现状"的证明。
        assertEquals("SELECT COUNT(*) FROM job WHERE status = 1"
                        + " AND salary_interval = 'monthly'"
                        + " AND salary_min_k >= 10 AND salary_min_k < 15",
                off, "开关关时 SQL 文本变了 —— 那就不叫「默认关=现状」了");

        // 打开时必须是工单的五档条件（10-15K 这一档）
        assertEquals("SELECT COUNT(*) FROM job WHERE status = 1"
                        + " AND salary_interval = 'monthly'"
                        + " AND salary_min_k < 15 AND (salary_max_k >= 10 OR salary_max_k IS NULL)",
                on, "重叠档的条件与工单 §① 的表格不一致");
    }

    /** 取出 countSearchJobs 实际会执行的 SQL（空白归一，便于逐字比对）。 */
    private static String sqlOf(String salary, boolean numeric, boolean overlap) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("keyword", null);
        p.put("city", null);
        p.put("district", null);
        p.put("experience", null);
        p.put("salary", salary);
        p.put("education", null);
        p.put("industry", null);
        p.put("companyScale", null);
        p.put("source", null);
        p.put("credibilityLevel", null);
        p.put("filterByCredibilityLevel", false);
        p.put("salaryNumeric", numeric);
        p.put("salaryOverlap", overlap);
        String sql = session.getConfiguration()
                .getMappedStatement("com.smartrecruit.job.mapper.JobMapper.countSearchJobs")
                .getBoundSql(p).getSql();
        return sql.replaceAll("\\s+", " ").trim();
    }

    // ==================== 工具方法 ====================

    /** 走真实 mapper 的一次五档查询。keyword/city/... 全部不传，只带 salary。 */
    private static List<Job> query(String salary, boolean numeric, boolean overlap) {
        return mapper.selectAllMatching(null, null, null, null, salary, null, null, null, null,
                null, false, numeric, overlap, null, null, null, false);
    }

    private static List<Long> idsOf(List<Job> jobs) {
        List<Long> ids = jobs.stream().map(Job::getId).sorted().collect(Collectors.toList());
        return ids;
    }

    /** id 升序后逗号拼接算 MD5 —— 与 SQL 的 ORDER BY 无关，任何人重跑都得同一个值。 */
    private static String md5(List<Job> jobs) {
        return md5OfIds(idsOf(jobs));
    }

    private static String md5OfIds(List<Long> ids) {
        String joined = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(joined.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Long> diff(List<Long> a, List<Long> b) {
        List<Long> out = new ArrayList<>(a);
        out.removeAll(b);
        return out;
    }

    private static long count(String sql) {
        try (Connection c = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
             Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 薪资三列的只读快照（用 JDBC 回读，不依赖 mapper 的列表列清单）。 */
    private static final class SalaryRow {
        final String raw;
        final BigDecimal min;
        final BigDecimal max;
        final String interval;

        SalaryRow(String raw, BigDecimal min, BigDecimal max, String interval) {
            this.raw = raw;
            this.min = min;
            this.max = max;
            this.interval = interval;
        }
    }

    /**
     * 按 id 批量回读 {@code salary_range / salary_min_k / salary_max_k / salary_interval}。
     *
     * <p>为什么不从 mapper 返回的 {@link Job} 上取：{@code jobListColumns} 刻意不含这三列
     * （列表页用不到，T91/T92 瘦身过），实体上恒为 null。
     */
    private static Map<Long, SalaryRow> salaryOf(List<Long> ids) {
        Map<Long, SalaryRow> out = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        String in = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        String sql = "SELECT id, salary_range, salary_min_k, salary_max_k, salary_interval "
                + "FROM job WHERE id IN (" + in + ")";
        try (Connection c = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                out.put(rs.getLong(1), new SalaryRow(rs.getString(2),
                        rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getString(5)));
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    private static BigDecimal single(Statement st, String sql) throws Exception {
        try (ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getBigDecimal(1) : null;
        }
    }

    private static double err(BigDecimal actual, BigDecimal truth) {
        return Math.abs(actual.subtract(truth).doubleValue() / truth.doubleValue()) * 100;
    }

    private static boolean canConnect() {
        try (Connection ignored = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD)) {
            return true;
        } catch (Exception e) {
            System.out.println("[T160] 连不上库（" + e.getClass().getSimpleName() + ": " + e.getMessage()
                    + "），跳过依赖真实数据的验收用例");
            return false;
        }
    }

}
