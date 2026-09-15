package com.smartrecruit.job.credibility;

import com.smartrecruit.job.employer.EmployerTypeClassifier;
import com.smartrecruit.job.employer.EmployerTypeResult;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.util.JobDescriptionParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T19 的离线自检入口 —— 把需求书 §2.4 / §3.4 / §5.2 变成可重复执行的一条命令。
 *
 * <p><b>它刻意不启动 Spring、不打 HTTP</b>：直接 JDBC 连库取真实岗位行，
 * 跑真实的 {@link EmployerTypeClassifier} 与 {@link CredibilityEvaluator}，
 * 再拿结果去比对 {@code employer_credibility_cases.sql} 里的期望值。
 * 好处是<b>改完代码立刻能验</b>，不必先重启服务（重启一次要等 Nacos 注册）。
 *
 * <p>期望值来自测试集 SQL 文件，脚本本身不硬编码任何一条期望 ——
 * 避免"改了规则、改了期望，两边一起改，断言永远绿"这种自欺欺人。
 *
 * <p>运行（在 {@code afterEnd} 目录下，Windows 用分号分隔 classpath）：
 * <pre>
 * java -Dfile.encoding=UTF-8 -cp "job-service/target/classes;common/target/classes;$(cat job-service/target/cp.txt)" \
 *      com.smartrecruit.job.credibility.EmployerCredibilitySelfCheck \
 *      --sql=employer_credibility_cases.sql
 * </pre>
 *
 * <p><b>证明断言不是摆设</b>（加 --break 后对应项必须报 FAIL 且进程非 0 退出）：
 * <ul>
 *   <li>{@code --break=<jobId>} 把该条 case 的期望身份改成一个不可能的值，身份断言必须 FAIL</li>
 *   <li>{@code --break=evidence}  把第一条信号的 matchedText 抹掉，证据完整性断言必须 FAIL</li>
 *   <li>{@code --break=stable}    第三次计算时给分数 +1，三次一致性断言必须 FAIL</li>
 * </ul>
 */
public final class EmployerCredibilitySelfCheck {

    private static final String DEFAULT_URL =
            "jdbc:mysql://localhost:3306/smart_resume?useSSL=false&serverTimezone=Asia/Shanghai&characterEncoding=utf8";

    private EmployerCredibilitySelfCheck() {
    }

    /** 一条 case 的期望值。 */
    private static final class ExpectedCase {
        long jobId;
        String employerType;
        String level;
        List<String> mustHave = new ArrayList<>();
        List<String> mustNotHave = new ArrayList<>();
        String purpose;
    }

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        String sqlFile = arg(args, "sql", "employer_credibility_cases.sql");
        String url = arg(args, "url", DEFAULT_URL);
        String user = arg(args, "user", "root");
        String password = arg(args, "password", "123456");
        String breakWhat = arg(args, "break", "");

        System.out.println("=== T19 招聘方身份与岗位可信度 自检 ===");
        System.out.println("测试集：" + sqlFile);
        if (!breakWhat.isEmpty()) {
            System.out.println("!! 破坏模式：--break=" + breakWhat + "（对应断言必须 FAIL）");
        }
        System.out.println();

        try (Connection conn = DriverManager.getConnection(url, user, password)) {
            executeSqlFile(conn, Path.of(sqlFile));
            List<ExpectedCase> cases = loadCases(conn);
            System.out.println("载入 case：" + cases.size() + " 条");
            System.out.println();

            CredibilityContext context = buildContext(conn);

            for (ExpectedCase expected : cases) {
                Job job = loadJob(conn, expected.jobId);
                if (job == null) {
                    failed++;
                    System.out.println("[FAIL] jobId=" + expected.jobId + " —— 库里查不到这条岗位");
                    continue;
                }
                runCase(job, expected, context, breakWhat);
            }

            System.out.println("---------------------------------------------");
            System.out.println("身份/等级/信号断言：PASS=" + passed + "  FAIL=" + failed);
            if (failed == 0) {
                System.out.println("自检通过。测试集 " + cases.size() + " 条全部符合预期。");
                System.exit(0);
            } else {
                System.out.println("自检失败：" + failed + " 条不符合预期。");
                System.exit(1);
            }
        }
    }

    // ==================== 单条 case ====================

    private static void runCase(Job job, ExpectedCase expected, CredibilityContext context, String breakWhat) {
        String expectType = expected.employerType;
        if (breakWhat.equals(String.valueOf(expected.jobId))) {
            // 破坏：把期望身份换成不可能值，这条必须 FAIL
            expectType = "BROKEN_" + expectType;
        }

        // 连算三次，验证可复现（需求书 §3.4 第 4 条）
        List<CredibilityResult> runs = new ArrayList<>();
        EmployerTypeResult employerType = null;
        for (int i = 0; i < 3; i++) {
            JobDescriptionParser.ParsedDescription parsed = JobDescriptionParser.parse(job.getDescription());
            employerType = EmployerTypeClassifier.classify(
                    job.getTitle(), job.getCompanyName(), job.getIndustry(), job.getDescription(), parsed);
            CredibilityResult result = CredibilityEvaluator.evaluate(job, employerType, parsed, context);
            if ("stable".equals(breakWhat) && i == 2) {
                result.setScore(result.getScore() + 1);
            }
            runs.add(result);
        }

        CredibilityResult first = runs.get(0);
        String signals = signalCodes(first);

        System.out.println("── jobId=" + expected.jobId + "  " + safe(job.getTitle()));
        System.out.println("   公司：" + safe(job.getCompanyName())
                + "｜薪资：" + safe(job.getSalaryRange()));
        System.out.println("   身份：实际=" + employerType.getType() + "(" + employerType.getLabel() + ")"
                + "  期望=" + expectType
                + "  → " + (expectType.equals(employerType.getType()) ? "PASS" : "FAIL"));

        report("身份 " + expected.jobId, expectType.equals(employerType.getType()));

        if (expected.level != null) {
            boolean ok = expected.level.equals(first.getLevel());
            System.out.println("   等级：实际=" + first.getLevel() + "(" + first.getLevelLabel() + ")"
                    + " 分=" + first.getScore() + "  期望=" + expected.level + "  → " + (ok ? "PASS" : "FAIL"));
            report("等级 " + expected.jobId, ok);
        }

        // 必须命中的信号
        for (String code : expected.mustHave) {
            boolean ok = signals.contains(code);
            if (!ok) {
                System.out.println("   !! 应命中但未命中信号：" + code + "（实际：" + signals + "）");
            }
            report("命中 " + code + " @" + expected.jobId, ok);
        }
        // 必须不命中的信号
        for (String code : expected.mustNotHave) {
            boolean ok = !signals.contains(code);
            if (!ok) {
                System.out.println("   !! 不应命中却命中信号：" + code);
            }
            report("不命中 " + code + " @" + expected.jobId, ok);
        }

        // 每条信号都必须带 matchedText —— 不对称原则的技术保证
        boolean evidenceOk = true;
        for (CredibilitySignal signal : first.getSignals()) {
            String matched = signal.getMatchedText();
            if ("evidence".equals(breakWhat) && matched != null) {
                matched = null;
            }
            if (matched == null || matched.isBlank()) {
                evidenceOk = false;
                System.out.println("   !! 信号 " + signal.getCode() + " 缺少 matchedText，违反可复核要求");
                if ("evidence".equals(breakWhat)) {
                    break;
                }
            }
        }
        report("证据完整 " + expected.jobId, evidenceOk);

        // 三次一致
        boolean stable = runs.get(1).getScore() == first.getScore()
                && runs.get(2).getScore() == first.getScore()
                && runs.get(1).getLevel().equals(first.getLevel())
                && runs.get(2).getLevel().equals(first.getLevel())
                && signalCodes(runs.get(1)).equals(signals)
                && signalCodes(runs.get(2)).equals(signals);
        if (!stable) {
            System.out.println("   !! 三次计算结果不一致：" + first.getScore() + "/"
                    + runs.get(1).getScore() + "/" + runs.get(2).getScore());
        }
        report("三次一致 " + expected.jobId, stable);

        System.out.println("   信号：" + signals);
        System.out.println("   用途：" + safe(expected.purpose));
        System.out.println();
    }

    private static void report(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
        }
    }

    private static String signalCodes(CredibilityResult result) {
        List<String> codes = new ArrayList<>();
        for (CredibilitySignal signal : result.getSignals()) {
            codes.add(signal.getCode() + "(" + signal.getDelta() + ")");
        }
        return String.join(",", codes);
    }

    // ==================== 数据加载 ====================

    private static void executeSqlFile(Connection conn, Path file) throws IOException, SQLException {
        String content = Files.readString(file, StandardCharsets.UTF_8);
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String rawLine : content.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("--")) {
                continue;
            }
            current.append(line).append(' ');
            if (line.endsWith(";")) {
                statements.add(current.toString());
                current.setLength(0);
            }
        }
        try (Statement stmt = conn.createStatement()) {
            for (String sql : statements) {
                stmt.execute(sql.trim());
            }
        }
    }

    private static List<ExpectedCase> loadCases(Connection conn) throws SQLException {
        List<ExpectedCase> cases = new ArrayList<>();
        String sql = "SELECT job_id, expect_employer_type, expect_level, must_have_signals,"
                + " must_not_have_signals, case_purpose FROM t19_expected_case ORDER BY job_id";
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ExpectedCase c = new ExpectedCase();
                c.jobId = rs.getLong("job_id");
                c.employerType = rs.getString("expect_employer_type");
                c.level = rs.getString("expect_level");
                c.mustHave = split(rs.getString("must_have_signals"));
                c.mustNotHave = split(rs.getString("must_not_have_signals"));
                c.purpose = rs.getString("case_purpose");
                cases.add(c);
            }
        }
        return cases;
    }

    /** 与生产 JobServiceImpl#buildContext 同源的批量上下文。 */
    private static CredibilityContext buildContext(Connection conn) throws SQLException {
        List<Map<String, Object>> skillRows = query(conn,
                "SELECT job_id AS jobId, COUNT(*) AS cnt FROM job_skill GROUP BY job_id");
        List<Map<String, Object>> dupRows = query(conn,
                "SELECT company_name AS companyName, title AS title, COUNT(*) AS cnt FROM job"
                        + " WHERE status = 1 GROUP BY company_name, title"
                        + " HAVING COUNT(*) >= " + CredibilityConstants.DUP_POSTS_THRESHOLD);
        List<String> hashes = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT url_hash FROM spider_log");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                hashes.add(rs.getString(1));
            }
        }
        return CredibilityContext.of(skillRows, dupRows, hashes);
    }

    private static Job loadJob(Connection conn, long jobId) throws SQLException {
        String sql = "SELECT id, source, source_url, title, company_name, city, salary_range,"
                + " experience_required, education_required, industry, company_scale, welfare,"
                + " description, status, published_at FROM job WHERE id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, jobId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Job job = new Job();
                job.setId(rs.getLong("id"));
                job.setSource(rs.getString("source"));
                job.setSourceUrl(rs.getString("source_url"));
                job.setTitle(rs.getString("title"));
                job.setCompanyName(rs.getString("company_name"));
                job.setCity(rs.getString("city"));
                job.setSalaryRange(rs.getString("salary_range"));
                job.setExperienceRequired(rs.getString("experience_required"));
                job.setEducationRequired(rs.getString("education_required"));
                job.setIndustry(rs.getString("industry"));
                job.setCompanyScale(rs.getString("company_scale"));
                job.setWelfare(rs.getString("welfare"));
                job.setDescription(rs.getString("description"));
                job.setStatus(rs.getInt("status"));
                job.setPublishedAt(rs.getTimestamp("published_at") == null ? null
                        : rs.getTimestamp("published_at").toLocalDateTime());
                return job;
            }
        }
    }

    private static List<Map<String, Object>> query(Connection conn, String sql) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            int columnCount = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= columnCount; i++) {
                    row.put(rs.getMetaData().getColumnLabel(i), rs.getObject(i));
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private static List<String> split(String value) {
        List<String> result = new ArrayList<>();
        if (value == null || value.isBlank()) {
            return result;
        }
        for (String part : value.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result;
    }

    private static String safe(String text) {
        if (text == null) {
            return "(空)";
        }
        return text.length() > 40 ? text.substring(0, 40) + "…" : text;
    }

    private static String arg(String[] args, String key, String defaultValue) {
        String prefix = "--" + key + "=";
        if (args != null) {
            for (String arg : args) {
                if (arg != null && arg.startsWith(prefix)) {
                    return arg.substring(prefix.length());
                }
            }
        }
        return defaultValue;
    }
}
