package com.smartrecruit.job.salary;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T149 回填脚本：把存量 {@code job.salary_range} 解析成三列。
 *
 * <h3>为什么是可执行脚本，而不是一段 SQL</h3>
 * 解析规则必须与入库用的是<b>同一份代码</b>（{@link SalaryParser}）。写成 SQL 就是第二份正则，
 * 迟早与 Java 那份漂移 —— 而漂移的表现是"新入库的岗位能筛、老岗位筛不出来"，
 * 没人能从数据上看出是哪一边错了。所以回填直接调 Java 解析器，只是入口换成了这里。
 *
 * <h3>为什么挂成 gated 测试</h3>
 * 项目没有引入 exec 插件（T16 铁律：不装新依赖），而 surefire 已经能带着
 * 全部依赖跑一个类 —— 用测试做载体，零新增依赖就能"可重复执行"。
 * <b>默认跳过</b>（{@code @EnabledIfSystemProperty}），所以 {@code mvn test} 永远不会写库：
 * 只有显式给 {@code -Dt149.backfill=run} 才会连数据库。
 *
 * <h3>幂等</h3>
 * 只处理 {@code salary_min_k IS NULL AND salary_range IS NOT NULL AND salary_range <> ''} 的行。
 * 解析成功的行下次不会被再选中；面议 / 解析失败的行会被重复扫到，但结果仍是 NULL（无写入），
 * 所以重复执行的输出是"扫描 N=面议条数、写入 0 行"，这本身就是幂等的证据。
 *
 * <h3>执行</h3>
 * <pre>
 * mvn -o -pl :job-service test -Dtest=SalaryBackfillRunnerTest -Dt149.backfill=run
 * </pre>
 * 连的库默认是本机开发库（改端口/账号见 {@link #DB_URL} 等常量，或用 -D 覆盖）。
 */
@EnabledIfSystemProperty(named = "t149.backfill", matches = "run",
        disabledReason = "回填会写库；仅在显式 -Dt149.backfill=run 时执行")
class SalaryBackfillRunnerTest {

    /** 默认连本机开发库；可用 -Dt149.db.url 覆盖（例如先在一个库副本上演练）。 */
    private static final String DB_URL = System.getProperty("t149.db.url",
            "jdbc:mysql://localhost:3306/smart_resume?useSSL=false&serverTimezone=Asia/Shanghai&characterEncoding=utf8");
    private static final String DB_USER = System.getProperty("t149.db.user", "root");
    private static final String DB_PASSWORD = System.getProperty("t149.db.password", "123456");

    /** 每多少条提交一次。整表才 1600 行，200 一批既能看清进度也不至于长事务。 */
    private static final int BATCH = 200;

    @Test
    void backfill() throws Exception {
        try (Connection conn = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD)) {
            conn.setAutoCommit(false);

            int total = scalar(conn, "SELECT COUNT(*) FROM job");
            int already = scalar(conn, "SELECT COUNT(*) FROM job WHERE salary_min_k IS NOT NULL");
            System.out.println("================ T149 薪资回填开始 ================");
            System.out.printf("全表行数            : %d%n", total);
            System.out.printf("已有 salary_min_k   : %d（本次跳过）%n", already);

            // ---- 待处理：只碰"三列还没算过、且原文非空"的行 ----
            List<long[]> ids = new ArrayList<>();
            List<String> raws = new ArrayList<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT id, salary_range FROM job "
                                 + "WHERE salary_min_k IS NULL AND salary_range IS NOT NULL AND salary_range <> '' "
                                 + "ORDER BY id")) {
                while (rs.next()) {
                    ids.add(new long[]{rs.getLong(1)});
                    raws.add(rs.getString(2));
                }
            }
            System.out.printf("本次待扫描          : %d 行（salary_min_k IS NULL 且原文非空）%n", ids.size());

            int parsed = 0;
            int failed = 0;
            int negotiable = 0;
            Map<String, Integer> failedSamples = new LinkedHashMap<>();

            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE job SET salary_min_k = ?, salary_max_k = ?, salary_interval = ? WHERE id = ?")) {
                int pending = 0;
                for (int i = 0; i < ids.size(); i++) {
                    long id = ids.get(i)[0];
                    String raw = raws.get(i);
                    SalaryParser.Result r = SalaryParser.analyze(raw);
                    switch (r.status()) {
                        case PARSED -> {
                            SalaryParser.Salary s = r.value();
                            ps.setBigDecimal(1, s.minK());
                            ps.setBigDecimal(2, s.maxK());
                            ps.setString(3, s.interval().code());
                            ps.setLong(4, id);
                            ps.addBatch();
                            parsed++;
                            pending++;
                        }
                        case FAILED -> {
                            failed++;
                            failedSamples.merge(raw, 1, Integer::sum);
                        }
                        case NEGOTIABLE -> negotiable++;
                    }
                    if (pending >= BATCH) {
                        ps.executeBatch();
                        conn.commit();
                        pending = 0;
                    }
                }
                if (pending > 0) {
                    ps.executeBatch();
                    conn.commit();
                }
            }

            // ---- 验收要求的四个数 ----
            System.out.println("---------------- 本次结果 ----------------");
            System.out.printf("总行数        : %d%n", total);
            System.out.printf("可解析（写入）: %d%n", parsed);
            System.out.printf("解析失败      : %d%n", failed);
            System.out.printf("面议或空      : %d%n", negotiable);

            if (!failedSamples.isEmpty()) {
                System.out.println("---------------- 失败样本（前 10 条原文） ----------------");
                int n = 0;
                for (Map.Entry<String, Integer> e : failedSamples.entrySet()) {
                    System.out.printf("  %-24s ×%d%n", e.getKey(), e.getValue());
                    if (++n >= 10) {
                        break;
                    }
                }
            }

            // ---- 回填后的全表口径（这是验收第 3 条要的数字） ----
            System.out.println("---------------- 回填后全表 ----------------");
            printBreakdown(conn);
            System.out.println("================ T149 薪资回填结束 ================");
        }
    }

    /** 回填后的分布：三列有值 / 面议 / 空串 / 时间基分布。 */
    private static void printBreakdown(Connection conn) throws Exception {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) AS total, "
                             + "SUM(salary_min_k IS NOT NULL) AS parsed, "
                             + "SUM(salary_min_k IS NULL AND salary_range = '面议') AS negotiate, "
                             + "SUM(salary_range = '') AS empty_cnt, "
                             + "SUM(salary_min_k IS NULL AND salary_range <> '' AND salary_range <> '面议') AS unresolved "
                             + "FROM job")) {
            if (rs.next()) {
                System.out.printf("全表 %d 行：三列有值 %d / 面议 %d / 空串 %d / 其余未解析 %d%n",
                        rs.getInt("total"), rs.getInt("parsed"), rs.getInt("negotiate"),
                        rs.getInt("empty_cnt"), rs.getInt("unresolved"));
            }
        }
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT IFNULL(salary_interval,'(NULL)') AS iv, COUNT(*) AS c "
                             + "FROM job GROUP BY salary_interval ORDER BY c DESC")) {
            System.out.println("时间基分布：");
            while (rs.next()) {
                System.out.printf("  %-8s %d%n", rs.getString("iv"), rs.getInt("c"));
            }
        }
        // 抽样核对：原文 → 三列（人工可读，报告里贴这段）
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT salary_range, salary_min_k, salary_max_k, salary_interval FROM job "
                             + "WHERE salary_min_k IS NOT NULL GROUP BY salary_range, salary_min_k, salary_max_k, salary_interval "
                             + "ORDER BY COUNT(*) DESC LIMIT 12")) {
            System.out.println("抽样（按出现次数倒序前 12 种写法）：");
            while (rs.next()) {
                BigDecimal min = rs.getBigDecimal(2);
                BigDecimal max = rs.getBigDecimal(3);
                System.out.printf("  %-18s → %8s / %-8s %s%n",
                        rs.getString(1), min, max, rs.getString(4));
            }
        }
    }

    private static int scalar(Connection conn, String sql) throws Exception {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }
}
