package com.smartrecruit.job.mapper;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import com.smartrecruit.job.dto.JdBackfillTarget;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T163 验收：{@code job.security_id} 这一列在<b>真库 + 真 SQL</b> 上确实能用。
 *
 * <h3>为什么这条必须连真库</h3>
 * 单测里的 mapper 全是 mock，它证明不了三件事：
 * <ol>
 *   <li>列真的存在且宽度够（{@code varchar(255)} 装得下 ~200 字符的加密串）；</li>
 *   <li>{@code selectJdBackfillByIds} 的 <b>列清单里真的有 security_id</b> ——
 *       漏了它，编排层永远拿到 null，"直连"这条路<b>静默失效</b>（返回 0 搜索，
 *       但全部记 notFound，看起来像岗位都没了）；</li>
 *   <li>{@code updateSecurityIdIfAbsent} 的 {@code AND (security_id IS NULL OR ...)}
 *       真的只在空时写（第二次调用必须返回 0 行）。</li>
 * </ol>
 *
 * <h3>写库怎么办</h3>
 * 全程一个事务，结束 {@code rollback()} —— 夹具行不会留在库里（{@code autoCommit=false}）。
 * 这不是"只读测试"，但它是"可回滚的写"：断言需要真值落进真列再读回来，
 * 否则"能写"这件事只能靠读代码相信。
 *
 * <h3>库不可用时自动跳过</h3>
 * 与 {@code SalaryTierT160Test} 同一套写法：没有 MySQL 的机器上显示 skipped，不会红。
 */
class SecurityIdT163DbTest {

    private static final String DB_URL = System.getProperty("t163.db.url",
            "jdbc:mysql://localhost:3306/smart_resume?useSSL=false&serverTimezone=Asia/Shanghai&characterEncoding=utf8");
    private static final String DB_USER = System.getProperty("t163.db.user", "root");
    private static final String DB_PASSWORD = System.getProperty("t163.db.password", "123456");

    /**
     * 与实测一致的<b>最长</b>值：332 字符（采集端缓存里 270 条的 max）。
     *
     * <p>刻意不用"看起来差不多"的 200：本列的宽度之争就是被 200 这个数字带偏的
     * （工单据 {@code api_server.py:181} 的"约 200 字符"写死 varchar(255)，
     * 而实测 90.4% 超过 255）。用 332 才能证明"最大那一档真能原样进库"。
     */
    private static final String SECURITY_ID = "a1B2c3D4e5F6g7H8i9J0".repeat(16) + "a1B2c3D4e5F6";

    private static final String SECURITY_ID_2 = "Z9y8X7w6V5u4T3s2R1q0".repeat(16) + "Z9y8X7w6V5u4";

    private static SqlSession session;
    private static JobMapper mapper;

    @BeforeAll
    static void openSession() throws Exception {
        Assumptions.assumeTrue(canConnect(), "本机没有可连的 smart_resume 库，跳过 T163 的 DB 验收用例");

        UnpooledDataSource ds = new UnpooledDataSource(
                "com.mysql.cj.jdbc.Driver", DB_URL, DB_USER, DB_PASSWORD);
        Configuration cfg = new Configuration(
                new Environment("t163-accept", new JdbcTransactionFactory(), ds));
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.addMapper(JobMapper.class);
        try (InputStream in = Resources.getResourceAsStream("mapper/JobMapper.xml")) {
            assertNotNull(in, "找不到 mapper/JobMapper.xml（src/main/resources 没被打进 classpath？）");
            new XMLMapperBuilder(in, cfg, "mapper/JobMapper.xml", cfg.getSqlFragments()).parse();
        }
        SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(cfg);
        // 不自动提交：夹具行测完 rollback 掉，库里不留痕迹。
        session = factory.openSession(false);
        mapper = session.getMapper(JobMapper.class);
    }

    @AfterAll
    static void rollbackAndClose() {
        if (session != null) {
            session.rollback(true);
            session.close();
        }
    }

    @Test
    @DisplayName("V1 列定义：varchar(512)、可空、且实测最长值（332 字符）原样存得下")
    void columnIsVarchar512AndHoldsLongestRealValue() throws Exception {
        try (Statement st = session.getConnection().createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COLUMN_TYPE, CHARACTER_MAXIMUM_LENGTH, IS_NULLABLE"
                             + "  FROM information_schema.COLUMNS "
                             + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' "
                             + "   AND COLUMN_NAME = 'security_id'")) {
            assertTrue(rs.next(), "job.security_id 不存在 —— 迁移脚本没执行？");
            System.out.println("[T163] 列定义：" + rs.getString(1) + " max_len=" + rs.getLong(2)
                    + " NULL=" + rs.getString(3));
            assertEquals("varchar(512)", rs.getString(1).toLowerCase());
            assertEquals(512L, rs.getLong(2));
            assertEquals("YES", rs.getString(3).toUpperCase());
        }

        long id = insertFixture("boss", "t163-v1-boss");
        assertEquals(1, mapper.updateSecurityIdIfAbsent(id, SECURITY_ID));

        assertEquals(332, SECURITY_ID.length(), "夹具应当就是实测上限那一档");
        assertEquals(SECURITY_ID.length(), readSecurityIdLength(id),
                "332 字符必须原样落库（255 的列在这里会直接 1406 或被截断）");
    }

    @Test
    @DisplayName("V2 只在空时写：第二次补写返回 0 行，值不会被覆盖")
    void updateIfAbsentDoesNotOverwrite() {
        long id = insertFixture("boss", "t163-v2-boss");

        assertEquals(1, mapper.updateSecurityIdIfAbsent(id, SECURITY_ID));
        assertEquals(0, mapper.updateSecurityIdIfAbsent(id, SECURITY_ID_2),
                "已有值时必须返回 0 行 —— 否则每次都覆盖，'这个键是哪次采集来的'就无从追溯");
        assertEquals(SECURITY_ID, readSecurityId(id), "值必须还是第一次写的那个");
    }

    @Test
    @DisplayName("V3 按 URL 补写：同样只在空时写（spider_log 命中那一路）")
    void updateBySourceUrlAlsoOnlyFillsBlank() {
        String url = "https://www.zhipin.com/job_detail/t163-v3-boss.html";
        long id = insertFixtureWithUrl("boss", url);

        assertEquals(1, mapper.updateSecurityIdBySourceUrl(url, SECURITY_ID));
        assertEquals(0, mapper.updateSecurityIdBySourceUrl(url, SECURITY_ID_2));
        assertEquals(SECURITY_ID, readSecurityId(id));
    }

    @Test
    @DisplayName("V4 回填目标查询带出 security_id（漏了它 → 直连静默失效）")
    void backfillTargetQueryCarriesSecurityId() {
        long bossId = insertFixture("boss", "t163-v4-boss");
        long liepinId = insertFixture("liepin", "t163-v4-liepin");
        mapper.updateSecurityIdIfAbsent(bossId, SECURITY_ID);

        List<JdBackfillTarget> targets = mapper.selectJdBackfillByIds(List.of(bossId, liepinId));
        assertEquals(2, targets.size());

        JdBackfillTarget boss = findById(targets, bossId);
        JdBackfillTarget liepin = findById(targets, liepinId);
        assertEquals(SECURITY_ID, boss.getSecurityId(),
                "selectJdBackfillByIds 的列清单里必须有 security_id");
        assertNull(liepin.getSecurityId(),
                "liepin 必须是 NULL —— 不是'' 也不是拿 source_job_id 顶替");
    }

    @Test
    @DisplayName("V5 存量数据事实：非 boss 来源的 security_id 全为 NULL（没有拿别的字段冒充）")
    void nonBossRowsHaveNoSecurityId() throws Exception {
        try (Statement st = session.getConnection().createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT source, COUNT(*) AS total,"
                             + "       SUM(security_id IS NOT NULL AND security_id <> '') AS filled"
                             + "  FROM job GROUP BY source ORDER BY source")) {
            while (rs.next()) {
                String source = rs.getString("source");
                long total = rs.getLong("total");
                long filled = rs.getLong("filled");
                System.out.printf("[T163] %-8s total=%-5d with_security_id=%d%n", source, total, filled);
                if (!"boss".equalsIgnoreCase(source)) {
                    assertEquals(0, filled, source + " 不允许有 security_id（采集端根本没返回这个字段）");
                }
            }
        }
    }

    // ==================== 夹具 ====================

    private static long insertFixture(String source, String sourceJobId) {
        return insertFixtureWithUrl(source, "https://example.com/" + sourceJobId + ".html", sourceJobId);
    }

    private static long insertFixtureWithUrl(String source, String url) {
        return insertFixtureWithUrl(source, url, url.substring(url.lastIndexOf('/') + 1));
    }

    /**
     * 夹具行：只写必填/必要列，security_id 留 NULL（要测的正是"从 NULL 到有值"）。
     * 用 JDBC 而不是 mapper：{@code insert} 来自 MyBatis-Plus 的 BaseMapper，
     * 在这个裸 MyBatis 会话里不可用 —— 而它也不是本类要验的对象
     * （本类验的是 T163 新增的两条 UPDATE 与一条 SELECT 的<b>列清单</b>）。
     */
    private static long insertFixtureWithUrl(String source, String url, String sourceJobId) {
        String sql = "INSERT INTO job (source, source_url, source_job_id, title, company_name, city,"
                + " status, jd_text, created_at, updated_at) "
                + "VALUES (?, ?, ?, 'Java开发工程师', '测试公司', '长沙岳麓区', 1, NULL, NOW(), NOW())";
        try (PreparedStatement ps = session.getConnection().prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, source);
            ps.setString(2, url);
            ps.setString(3, sourceJobId);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                assertTrue(keys.next(), "拿不到自增 id");
                return keys.getLong(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException("夹具行插入失败：" + e.getMessage(), e);
        }
    }

    private static String readSecurityId(long id) {
        try (PreparedStatement ps = session.getConnection()
                .prepareStatement("SELECT security_id FROM job WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static int readSecurityIdLength(long id) {
        try (PreparedStatement ps = session.getConnection()
                .prepareStatement("SELECT CHAR_LENGTH(IFNULL(security_id, '')) FROM job WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getInt(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static JdBackfillTarget findById(List<JdBackfillTarget> targets, long id) {
        return targets.stream()
                .filter(t -> t.getId() != null && t.getId() == id)
                .findFirst()
                .orElseThrow(() -> new AssertionError("查询结果里没有 id=" + id));
    }

    private static boolean canConnect() {
        try (Connection ignored = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD)) {
            return true;
        } catch (Exception e) {
            System.out.println("[T163] 连不上库（" + e.getClass().getSimpleName() + ": " + e.getMessage()
                    + "），跳过依赖真实列的验收用例");
            return false;
        }
    }
}
