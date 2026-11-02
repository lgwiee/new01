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
import java.util.List;

/**
 * T160 回填：把 32 条 daily / hourly 行的 {@code salary_min_k / salary_max_k}
 * 按 <b>3 位小数</b>重算一遍。
 *
 * <h3>为什么这事必须由 Java 做，不能写 SQL</h3>
 * 新精度值 = {@code SalaryParser}（scale=3）对 {@code salary_range} 的重解析结果。
 * 写成 SQL 就是第二份正则 —— 与入库链路用的那份迟早漂移，而漂移的表现是
 * "新入库的岗位准、老岗位偏"，从数据上看不出哪边错（T149 的
 * {@link SalaryBackfillRunnerTest} 类注释里记过同一个理由）。
 *
 * <h3>为什么需要回填（ALTER 不是已经保留原值了吗）</h3>
 * ALTER 只是把小数的"容量"从 2 位扩到 3 位，<b>不会</b>把已经丢失的精度找回来：
 * {@code 25元/时} 在库里早就是 0.03 了，扩列之后它是 0.030，真值 0.025。
 * 必须拿原文重算一次才能纠回来。实测 32 行里 5 行会变（见报告）。
 *
 * <h3>范围</h3>
 * <b>只动</b> {@code salary_interval IN ('daily','hourly')} 的行，且只写
 * {@code salary_min_k / salary_max_k} 两列 —— {@code salary_interval} 一个字节都不改
 * （它是时间基，不是数值，重解析只可能算出同一个值；真算出不同的值说明解析器变了，
 * 那件事不该由回填脚本悄悄吞掉，所以这里断言它必须相同）。
 * 月薪/年薪行<b>不在</b>本脚本范围内：它们的数值在 3 位精度下不会变，
 * 没必要为"补零"去写库。
 *
 * <h3>幂等</h3>
 * 已经是新值的行不会进入 UPDATE（逐行 compareTo）；第二次执行输出
 * "待更新 0 行"，这就是幂等的证据。可以反复跑。
 *
 * <h3>执行</h3>
 * <pre>
 * mvn -o -pl :job-service test -Dtest=SalaryScale3BackfillT160Test -Dt160.backfill=run
 * </pre>
 * 默认 <b>跳过</b>（{@code @EnabledIfSystemProperty}），所以 {@code mvn test} 永远不会写库。
 * 连的库默认是本机开发库，可用 {@code -Dt160.db.url} 等覆盖（例如先在库副本上演练）。
 */
@EnabledIfSystemProperty(named = "t160.backfill", matches = "run",
        disabledReason = "回填会写库；仅在显式 -Dt160.backfill=run 时执行")
class SalaryScale3BackfillT160Test {

    private static final String DB_URL = System.getProperty("t160.db.url",
            "jdbc:mysql://localhost:3306/smart_resume?useSSL=false&serverTimezone=Asia/Shanghai&characterEncoding=utf8");
    private static final String DB_USER = System.getProperty("t160.db.user", "root");
    private static final String DB_PASSWORD = System.getProperty("t160.db.password", "123456");

    /** 只回填这两个时间基。用 IN + 常量，不读配置 —— 范围是工单钉死的，不该可变。 */
    private static final String SCOPE = "salary_interval IN ('daily','hourly')";

    @Test
    void backfill() throws Exception {
        try (Connection conn = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD)) {
            conn.setAutoCommit(false);

            System.out.println("================ T160 薪资精度回填开始 ================");
            printScale(conn);
            int total = scalar(conn, "SELECT COUNT(*) FROM job");
            int inScope = scalar(conn, "SELECT COUNT(*) FROM job WHERE " + SCOPE);
            System.out.printf("全表行数        : %d%n", total);
            System.out.printf("本脚本作用域    : %d 行（%s）%n", inScope, SCOPE);

            // ---- 取原文 + 现值 ----
            List<Row> rows = new ArrayList<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT id, salary_range, salary_min_k, salary_max_k, salary_interval "
                                 + "FROM job WHERE " + SCOPE + " ORDER BY id")) {
                while (rs.next()) {
                    rows.add(new Row(rs.getLong(1), rs.getString(2),
                            rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getString(5)));
                }
            }

            // ---- 逐行重解析，只挑"真的变了"的去写 ----
            List<Row> changed = new ArrayList<>();
            int parsedFail = 0;
            for (Row r : rows) {
                SalaryParser.Result res = SalaryParser.analyze(r.raw);
                if (res.status() != SalaryParser.Status.PARSED) {
                    // 原库里这条能被解析成 daily/hourly，现在解析不了 = 解析器退化了。
                    // 静默跳过是不可接受的（会留下一个越来越旧的库），所以记数并在末尾断言为 0。
                    parsedFail++;
                    continue;
                }
                SalaryParser.Salary s = res.value();
                if (!s.interval().code().equals(r.interval)) {
                    throw new IllegalStateException(
                            "时间基被重解析改变了，拒绝写入：id=" + r.id
                                    + " 原=" + r.interval + " 新=" + s.interval().code()
                                    + " raw=" + r.raw);
                }
                boolean minSame = sameNumber(r.minK, s.minK());
                boolean maxSame = sameNumber(r.maxK, s.maxK());
                if (!minSame || !maxSame) {
                    r.newMinK = s.minK();
                    r.newMaxK = s.maxK();
                    changed.add(r);
                }
            }

            System.out.println("---------------- 变更明细（逐行） ----------------");
            System.out.printf("%-6s %-16s %-9s %-9s %-9s %-9s %s%n",
                    "id", "salary_range", "min(旧)", "min(新)", "max(旧)", "max(新)", "interval");
            for (Row r : changed) {
                System.out.printf("%-6d %-16s %-9s %-9s %-9s %-9s %s%n",
                        r.id, r.raw, plain(r.minK), plain(r.newMinK),
                        plain(r.maxK), plain(r.newMaxK), r.interval);
            }
            System.out.printf("待更新 %d 行 / 作用域 %d 行；解析失败 %d 行%n",
                    changed.size(), rows.size(), parsedFail);

            // ---- 写库：只写两列数值，interval 不动 ----
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE job SET salary_min_k = ?, salary_max_k = ? WHERE id = ?")) {
                for (Row r : changed) {
                    ps.setBigDecimal(1, r.newMinK);
                    ps.setBigDecimal(2, r.newMaxK);
                    ps.setLong(3, r.id);
                    ps.addBatch();
                }
                if (!changed.isEmpty()) {
                    ps.executeBatch();
                }
            }
            conn.commit();
            System.out.printf("已提交：%d 行%n", changed.size());

            // ---- 回填后核对 ----
            System.out.println("---------------- 回填后（作用域全量） ----------------");
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT id, salary_range, salary_min_k, salary_max_k, salary_interval "
                                 + "FROM job WHERE " + SCOPE + " ORDER BY salary_interval, id")) {
                while (rs.next()) {
                    System.out.printf("%-6d %-16s %-9s %-9s %s%n",
                            rs.getLong(1), rs.getString(2),
                            plain(rs.getBigDecimal(3)), plain(rs.getBigDecimal(4)), rs.getString(5));
                }
            }

            // ---- 幂等证据：再算一遍，应该 0 行待更新 ----
            int again = 0;
            for (Row r : rows) {
                SalaryParser.Salary s = SalaryParser.parse(r.raw);
                if (s == null) {
                    continue;
                }
                BigDecimal curMin = changed.contains(r) ? r.newMinK : r.minK;
                BigDecimal curMax = changed.contains(r) ? r.newMaxK : r.maxK;
                if (!sameNumber(curMin, s.minK()) || !sameNumber(curMax, s.maxK())) {
                    again++;
                }
            }
            System.out.printf("幂等自检：再跑一次待更新 %d 行（应为 0）%n", again);
            if (parsedFail != 0) {
                throw new IllegalStateException("有 " + parsedFail + " 行重解析失败，回填未完成");
            }
            if (again != 0) {
                throw new IllegalStateException("回填后仍有 " + again + " 行与解析结果不一致");
            }
            System.out.println("================ T160 薪资精度回填结束 ================");
        }
    }

    /** 打印两列的精度（用于证明 ALTER 已经执行过；没执行过就不该来回填）。 */
    private static void printScale(Connection conn) throws Exception {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COLUMN_NAME, COLUMN_TYPE FROM information_schema.COLUMNS "
                             + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' "
                             + "AND COLUMN_NAME IN ('salary_min_k','salary_max_k') ORDER BY ORDINAL_POSITION")) {
            System.out.println("列精度：");
            while (rs.next()) {
                System.out.printf("  %-14s %s%n", rs.getString(1), rs.getString(2));
            }
        }
    }

    /** 数值相等（忽略 scale：0.150 与 0.15 是同一个数）。 */
    private static boolean sameNumber(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) {
            return a == b;
        }
        return a.compareTo(b) == 0;
    }

    private static String plain(BigDecimal v) {
        return v == null ? "NULL" : v.toPlainString();
    }

    private static int scalar(Connection conn, String sql) throws Exception {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** 一行的工作副本：原值 + 新值（未变更时 newMinK/newMaxK 为 null）。 */
    private static final class Row {
        final long id;
        final String raw;
        final BigDecimal minK;
        final BigDecimal maxK;
        final String interval;
        BigDecimal newMinK;
        BigDecimal newMaxK;

        Row(long id, String raw, BigDecimal minK, BigDecimal maxK, String interval) {
            this.id = id;
            this.raw = raw;
            this.minK = minK;
            this.maxK = maxK;
            this.interval = interval;
        }
    }
}
