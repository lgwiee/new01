package com.smartrecruit.match;

import com.alibaba.fastjson.JSON;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.feign.JobFeignClient;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.JobPageDTO;
import com.smartrecruit.match.scoring.MatchScoringEngine;
import com.smartrecruit.match.scoring.ScoringDataLoader;
import com.smartrecruit.match.scoring.SkillRelationGraph;
import com.smartrecruit.match.scoring.model.JobProfile;
import com.smartrecruit.match.scoring.model.JobSkillRef;
import com.smartrecruit.match.scoring.model.MatchScoreResult;
import com.smartrecruit.match.scoring.model.ResumeProfile;
import com.smartrecruit.match.scoring.model.SkillRelationRow;
import com.smartrecruit.common.result.Result;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T87 Part 二：A–E 档回归（阿寻独立 harness，不复用 DSH 的盲标口径）。
 *
 * <p>做法：用真实 {@link MatchScoringEngine} 把 resume 20 对全部 333 个在招岗位打分，
 * 按 {@link MatchScoreConstants} 的固定档位边界落到 A/B/C/D/E，统计各档数量与平均分。
 * 然后<b>在 JVM 内</b>重建一张"去除 skill_relation id 61–65 五条边"的关系图重新打分，
 * 与含边版本对比——不碰数据库、不需要 delete+restore，数字等价于"临时删边后重跑"。
 *
 * <p>判据（来自派单）：若含边后的 A 档占比相对去边后涨到 2 倍以上、且涨点没有语义依据，
 * 则判定为"过 boosting"，应下调/删除那 5 条边。本测试只产出证据，结论交给用户拍板。
 */
@SpringBootTest
class BandRegression {

    private static final Logger log = LoggerFactory.getLogger(BandRegression.class);

    /** T87 新增、待回归的 5 条边（DSH 在 id 61–65 写入）。 */
    private static final String EXCLUDED_IDS = "61,62,63,64,65";

    @Autowired
    private ScoringDataLoader scoringDataLoader;
    @Autowired
    private JobFeignClient jobFeignClient;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final String[] BANDS = {"A", "B", "C", "D", "E"};

    @Test
    void resume20BandRegression() {
        Long resumeId = 20L;
        // 与已提交 GT 的 resume 20 元信息一致（库内 resume 表同值）
        String city = "广州";
        String salary = "15-25K";
        ResumeDTO rd = new ResumeDTO();
        rd.setId(resumeId);
        rd.setExpectedCity(city);
        rd.setExpectedSalary(salary);
        ResumeProfile rp = scoringDataLoader.loadResumeProfile(rd);

        // Feign 拉岗位需要登录态（T51，白名单空）—— 走简历归属用户本人，不放宽鉴权
        attachOwnerAuth(resumeId);

        List<JobDetailDTO> allJobs = fetchOnSaleJobs();
        Map<Long, List<JobSkillRef>> jobSkillsByJob = scoringDataLoader.loadJobSkillsByJob();

        SkillRelationGraph withGraph = scoringDataLoader.loadRelationGraph();
        SkillRelationGraph withoutGraph = buildWithoutEdgesGraph();

        int n = allJobs.size();
        int[] cntWith = new int[5];
        int[] cntWithout = new int[5];
        BigDecimal[] sumWith = new BigDecimal[5];
        BigDecimal[] sumWithout = new BigDecimal[5];
        for (int i = 0; i < 5; i++) {
            sumWith[i] = BigDecimal.ZERO;
            sumWithout[i] = BigDecimal.ZERO;
        }
        BigDecimal totalWith = BigDecimal.ZERO;
        BigDecimal totalWithout = BigDecimal.ZERO;

        // 记录"因 5 条边而从低档升到高档"的岗位（支持语义依据判断）
        List<String> promoted = new ArrayList<>();

        for (JobDetailDTO job : allJobs) {
            JobProfile jp = scoringDataLoader.buildJobProfile(job, jobSkillsByJob);
            MatchScoreResult rWith = MatchScoringEngine.score(rp, jp, withGraph);
            MatchScoreResult rWithout = MatchScoringEngine.score(rp, jp, withoutGraph);
            int iw = bandIndex(rWith.getBand());
            int io = bandIndex(rWithout.getBand());
            cntWith[iw]++;
            cntWithout[io]++;
            BigDecimal tw = rWith.getTotal();
            BigDecimal two = rWithout.getTotal();
            sumWith[iw] = sumWith[iw].add(tw);
            sumWithout[io] = sumWithout[io].add(two);
            totalWith = totalWith.add(tw);
            totalWithout = totalWithout.add(two);
            // 档位提升：去边后的档位序数 > 含边后（序数越大档越低），所以"升档"= io > iw
            if (io > iw) {
                promoted.add(String.format("job %d: %s→%s (%.2f→%.2f)",
                        job.getId(), rWithout.getBand(), rWith.getBand(), two, tw));
            }
        }

        StringBuilder sb = new StringBuilder("\n===== T87 Part二 A-E 档回归（resume 20 × ").append(n).append(" 在招岗）=====\n");
        sb.append("含边(61-65, 当前):\n");
        appendBandTable(sb, cntWith, sumWith, n);
        sb.append(String.format("  总体平均分(含边) = %.2f%n", totalWith.doubleValue() / n));
        sb.append("去边(不含61-65):\n");
        appendBandTable(sb, cntWithout, sumWithout, n);
        sb.append(String.format("  总体平均分(去边) = %.2f%n", totalWithout.doubleValue() / n));

        int aWith = cntWith[0], aWithout = cntWithout[0];
        double ratioWith = aWith * 100.0 / n;
        double ratioWithout = aWithout * 100.0 / n;
        double multiple = ratioWithout > 0 ? ratioWith / ratioWithout : Double.POSITIVE_INFINITY;
        sb.append(String.format("%nA 档占比: 含边 %.2f%% (%d/%d)  vs  去边 %.2f%% (%d/%d)%n",
                ratioWith, aWith, n, ratioWithout, aWithout, n));
        sb.append(String.format("含边 A 占比 / 去边 A 占比 = %.2fx%n", multiple));

        sb.append(String.format("%n因 5 条边而升档的岗位数 = %d%n", promoted.size()));
        int show = Math.min(promoted.size(), 20);
        for (int i = 0; i < show; i++) {
            sb.append("  ").append(promoted.get(i)).append("\n");
        }

        // —— 判据输出（只给证据，结论交用户） ——
        sb.append("\n判据(派单): 含边 A 占比≥去边 A 占比的 2 倍且无语义依据 ⇒ 过 boosting，建议下调/删除 5 条边。\n");
        if (multiple >= 2.0) {
            sb.append("⚠ 触发过 boosting 嫌疑（含边 A 占比 ≥ 2× 去边）。下方升档岗位清单即“语义依据”核查对象：\n");
            sb.append("   若升档岗位确实因 Spring<->Spring Boot / vue<->Vue3 / SpringCloud<->Spring Cloud / 微服务<->微服务经验/架构 这些边把简历已具备的邻近技能顶了分，则属合理；否则属过 boosting。\n");
            sb.append("   这些边把简历已具备的邻近技能顶了分，则属合理；否则属过 boosting。\n");
        } else {
            sb.append("未触发过 boosting 嫌疑（含边 A 占比 < 2× 去边）。5 条边对 A 档的拉动在合理区间。\n");
        }

        // ASCII-only 汇总（便于脚本精确抓取，避免中文编码干扰）
        sb.append(String.format(
                "SUMMARY_ASCII n=%d with_A=%d with_B=%d with_C=%d with_D=%d with_E=%d"
                        + " without_A=%d without_B=%d without_C=%d without_D=%d without_E=%d"
                        + " avg_with=%.2f avg_without=%.2f ratio_with=%.2f ratio_without=%.2f multiple=%.2f promoted=%d%n",
                n, cntWith[0], cntWith[1], cntWith[2], cntWith[3], cntWith[4],
                cntWithout[0], cntWithout[1], cntWithout[2], cntWithout[3], cntWithout[4],
                totalWith.doubleValue() / n, totalWithout.doubleValue() / n,
                ratioWith, ratioWithout, multiple, promoted.size()));

        log.info(sb.toString());
    }

    private void appendBandTable(StringBuilder sb, int[] cnt, BigDecimal[] sum, int n) {
        for (int i = 0; i < 5; i++) {
            double avg = cnt[i] > 0 ? sum[i].doubleValue() / cnt[i] : 0.0;
            sb.append(String.format("  %s 档: 数量=%d (%.2f%%)  档内平均分=%.2f%n",
                    BANDS[i], cnt[i], cnt[i] * 100.0 / n, avg));
        }
    }

    private int bandIndex(String band) {
        for (int i = 0; i < 5; i++) {
            if (BANDS[i].equals(band)) {
                return i;
            }
        }
        return 4; // 未知 → 当作 E
    }

    /** 在 JVM 内重建"去除 61–65"的关系图；直接按 id 排除，不碰数据库。 */
    private SkillRelationGraph buildWithoutEdgesGraph() {
        List<SkillRelationRow> rows = jdbcTemplate.query(
                "SELECT parent_skill_id, child_skill_id, relation_type, weight "
                        + "FROM skill_relation WHERE id NOT IN (" + EXCLUDED_IDS + ")",
                (rs, i) -> {
                    SkillRelationRow row = new SkillRelationRow();
                    long p = rs.getLong("parent_skill_id");
                    long c = rs.getLong("child_skill_id");
                    if (rs.wasNull()) {
                        return null;
                    }
                    row.setParentSkillId(p);
                    row.setChildSkillId(c);
                    int t = rs.getInt("relation_type");
                    row.setRelationType(rs.wasNull() ? null : t);
                    row.setWeight(rs.getBigDecimal("weight"));
                    return row;
                });
        return new SkillRelationGraph(rows);
    }

    private void attachOwnerAuth(Long resumeId) {
        Long userId = jdbcTemplate.queryForObject("SELECT user_id FROM resume WHERE id = ?", Long.class, resumeId);
        String username = jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
        String role = String.valueOf(jdbcTemplate.queryForObject("SELECT role FROM sys_user WHERE id = ?", Integer.class, userId));
        String token = JwtUtils.generateToken(userId, username, role);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + token);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private List<JobDetailDTO> fetchOnSaleJobs() {
        // 在招岗位共 333 个，单页 500 足够一次取回
        Result<JobPageDTO> result = jobFeignClient.searchOnSaleJobs(1, 500, false);
        JobPageDTO pageDto = result == null ? null : result.getData();
        if (pageDto == null || pageDto.getRecords() == null) {
            return new ArrayList<>();
        }
        return pageDto.getRecords();
    }
}
