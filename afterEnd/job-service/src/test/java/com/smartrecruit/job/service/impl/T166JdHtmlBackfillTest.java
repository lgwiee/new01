package com.smartrecruit.job.service.impl;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T166 一次性回填：把库里<b>已经带 HTML 标签</b>的 jd_text 按
 * {@link JobIngestServiceImpl#htmlToPlainText} 洗一遍。
 *
 * <h3>为什么写成"手动触发的测试"而不是接口 / 定时任务</h3>
 * <ol>
 *   <li>入库路径已经洗过了（{@code prepareJdText}），这条只处理<b>历史数据</b>，
 *       跑完就永久不需要再跑 —— 挂个接口进生产代码，等于给"重新洗全表"留了个后门；</li>
 *   <li>本单不许重启 8083，新代码进不了正在跑的那个进程，接口根本调不到；</li>
 *   <li>它调的必须是<b>入库用的同一个函数</b>（包级可见的 {@code htmlToPlainText}）。
 *       另写一版 SQL 或 Java 逻辑去洗，等于"回填洗的"和"以后入库洗的"是两套口径，
 *       验收就没意义了。</li>
 * </ol>
 *
 * <h3>怎么跑</h3>
 * <pre>
 *   mvn -o -pl :job-service -am -Dtest=T166JdHtmlBackfillTest \
 *       -Dsurefire.failIfNoSpecifiedTests=false -Dt166.backfill=true test
 * </pre>
 * 不带 {@code -Dt166.backfill=true} 时整条用例 <b>skipped</b>（正常 {@code mvn test} 不会动库）。
 *
 * <h3>安全阀</h3>
 * <ol>
 *   <li><b>没备份就不许动</b>：{@code job_bak_t166} 不存在、或行数少于待洗行数 → 直接失败；</li>
 *   <li><b>逐行比对再写</b>：{@code UPDATE … WHERE id=? AND jd_text=?}，行在过程中被改过就跳过，
 *       不覆盖别人的写入；</li>
 *   <li><b>幂等</b>：洗后与原值相同的行根本不进 SQL；第二遍扫描必须 0 行更新（用例里真的跑两遍）；</li>
 *   <li><b>不缩水</b>：任何一行洗后长度低于"正文本身（去标签后的非空白字符）"的 85% 就失败并停止 —— 那说明洗的是正文，不是标签。</li>
 * </ol>
 */
class T166JdHtmlBackfillTest {

    private static final String DB_URL = System.getProperty("t166.db.url",
            "jdbc:mysql://localhost:3306/smart_resume?useSSL=false&serverTimezone=Asia/Shanghai&characterEncoding=utf8");
    private static final String DB_USER = System.getProperty("t166.db.user", "root");
    private static final String DB_PASSWORD = System.getProperty("t166.db.password", "123456");

    /** 与入库清洗同一套判定：像标签才洗（{@code 1<2} 这种正文不算）。 */
    private static final String TAG_PREDICATE = "jd_text REGEXP '</?[a-zA-Z][a-zA-Z0-9]*[^<>]*>'";

    private static final int SAMPLE_PRINT = 5;

    @Test
    @DisplayName("T166 回填：脏行 → 0，跑两遍第二遍 updated=0，长度不缩水")
    void backfillExistingDirtyJdRows() throws Exception {
        Assumptions.assumeTrue(Boolean.parseBoolean(System.getProperty("t166.backfill", "false")),
                "一次性回填：未带 -Dt166.backfill=true，跳过（不连库、不改数据）");

        try (Connection conn = DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD)) {
            int dirtyBefore = count(conn, "SELECT COUNT(*) FROM job WHERE " + TAG_PREDICATE);
            int backupRows = count(conn, "SELECT COUNT(*) FROM job_bak_t166");
            System.out.println("[T166] 待洗脏行(含任意标签) = " + dirtyBefore + "，备份表 job_bak_t166 = "
                    + backupRows + " 行");
            if (dirtyBefore == 0) {
                // 已经洗过（或本来就是干净的）：不报错 —— 这是"一次性回填"，重跑应当无事退出。
                // 真要排查"是不是连错库"，看上面打印的备份表行数即可（应该是 144）。
                System.out.println("[T166] 没有待洗的行，无事退出（已洗过，或库连错了 —— 核对上面的备份表行数）");
                return;
            }
            assertTrue(backupRows >= dirtyBefore,
                    "备份表行数(" + backupRows + ")少于待洗行数(" + dirtyBefore + ")，先建备份：\n"
                            + "  CREATE TABLE job_bak_t166 AS SELECT id, jd_text FROM job WHERE " + TAG_PREDICATE + ";");

            // ---------- 第一遍 ----------
            List<long[]> samples = new ArrayList<>();
            List<String> sampleBefore = new ArrayList<>();
            List<String> sampleAfter = new ArrayList<>();
            int updated = wash(conn, samples, sampleBefore, sampleAfter);
            int dirtyAfterFirst = count(conn, "SELECT COUNT(*) FROM job WHERE " + TAG_PREDICATE);
            System.out.println("[T166] 第一遍 updated = " + updated + "，剩余脏行 = " + dirtyAfterFirst);

            // ---------- 第二遍（幂等证明） ----------
            int updatedAgain = wash(conn, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
            int dirtyAfterSecond = count(conn, "SELECT COUNT(*) FROM job WHERE " + TAG_PREDICATE);
            System.out.println("[T166] 第二遍 updated = " + updatedAgain + "，剩余脏行 = " + dirtyAfterSecond);

            // ---------- 抽样报告 ----------
            for (int i = 0; i < sampleBefore.size(); i++) {
                System.out.println(String.format("[T166] 样本 id=%d  %d 字 → %d 字%n"
                                + "        before: %s%n        after : %s",
                        samples.get(i)[0], samples.get(i)[1], samples.get(i)[2],
                        sampleBefore.get(i), sampleAfter.get(i)));
            }
            assertEquals(0, dirtyAfterFirst, "第一遍之后不该再有带标签的 jd_text");
            assertEquals(0, updatedAgain, "第二遍必须 0 行更新（洗过的行不再变）");
            assertEquals(0, dirtyAfterSecond);
        }
    }

    /** 扫一遍脏行并按入库口径洗；返回真正改了库的行数。 */
    private static int wash(Connection conn, List<long[]> samples,
                            List<String> sampleBefore, List<String> sampleAfter) throws Exception {
        List<long[]> targets = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT id, jd_text FROM job WHERE " + TAG_PREDICATE + " ORDER BY id")) {
            while (rs.next()) {
                targets.add(new long[]{rs.getLong(1)});
                texts.add(rs.getString(2));
            }
        }
        if (targets.isEmpty()) {
            return 0;
        }
        int updated = 0;
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE job SET jd_text=? WHERE id=? AND jd_text=?")) {
            for (int i = 0; i < targets.size(); i++) {
                long id = targets.get(i)[0];
                String before = texts.get(i);
                String after = JobIngestServiceImpl.htmlToPlainText(before);
                if (after == null || after.isBlank()) {
                    throw new IllegalStateException("id=" + id + " 洗后为空 —— 整条正文会被清掉，停止回填");
                }
                // 缩水闸不能拿"原文长度"当分母：这些行的原文里标签占比可以到 40%
                //（id=319 实测 141 字里 55 字是 <div></div>），按原文比会把"只删了标签"
                // 误判成"吃掉了正文"。分母换成**去掉标签后的非空白字符数**，也就是正文本身。
                int bodyChars = before.replaceAll("<[^>]*>", "")
                        .replaceAll("[\\s\\u00a0\\u3000]+", "").length();
                if (after.length() < bodyChars * 0.85) {
                    throw new IllegalStateException("id=" + id + " 洗后 " + after.length()
                            + " 字，正文本身 " + bodyChars + " 字，疑似吃掉正文，停止回填");
                }
                if (after.equals(before)) {
                    continue;
                }
                ps.setString(1, after);
                ps.setLong(2, id);
                ps.setString(3, before);
                if (ps.executeUpdate() == 1) {
                    updated++;
                    if (samples.size() < SAMPLE_PRINT) {
                        samples.add(new long[]{id, before.length(), after.length()});
                        sampleBefore.add(head(before));
                        sampleAfter.add(head(after));
                    }
                }
            }
        }
        return updated;
    }

    /** 首 40 字，换行打成字面 {@code \\n}，便于在一行里看清 before/after 的差别。 */
    private static String head(String text) {
        String flat = text.replace("\r", "").replace("\n", "\\n");
        return flat.length() <= 40 ? flat : flat.substring(0, 40) + "…";
    }

    private static int count(Connection conn, String sql) throws Exception {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }
}
