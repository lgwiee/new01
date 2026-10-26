package com.smartrecruit.match;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.feign.JobFeignClient;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.JobPageDTO;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.scoring.MatchScoringEngine;
import com.smartrecruit.match.scoring.ScoringDataLoader;
import com.smartrecruit.match.scoring.SkillRelationGraph;
import com.smartrecruit.match.scoring.model.DimensionScore;
import com.smartrecruit.match.scoring.model.JobProfile;
import com.smartrecruit.match.scoring.model.JobSkillRef;
import com.smartrecruit.match.scoring.model.MatchScoreResult;
import com.smartrecruit.match.scoring.model.ResumeProfile;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 只读诊断（2026-10-21）：**跨源分数为什么不可比** —— 同一简历、同一城市，BOSS vs 猎聘 五维明细。
 *
 * <p>不改任何评分逻辑，只打印：岗位原始字段（薪资/学历/经验/技能数）、五维得分与理由、总分。
 * 目的是判断差异来自"数据形态"（薪资串/学历写法/技能缺失）还是"引擎对不同平台不公平"。
 */
@SpringBootTest
class SourceScoreDiagnostic {

    private static final int PAGE_SIZE = 500;

    @Autowired
    private JobFeignClient jobFeignClient;
    @Autowired
    private ScoringDataLoader scoringDataLoader;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void whySourcesDiffer() {
        // 与 RecallEvaluator 一样：用简历归属用户的身份构造登录态（不伪造管理员）
        Long userId = jdbcTemplate.queryForObject("SELECT user_id FROM resume WHERE id = ?", Long.class, 20L);
        String username = jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
        String role = String.valueOf(jdbcTemplate.queryForObject("SELECT role FROM sys_user WHERE id = ?", Integer.class, userId));
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + JwtUtils.generateToken(userId, username, role));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));

        ResumeDTO rd = new ResumeDTO();
        rd.setId(20L);
        rd.setExpectedCity("广州");
        rd.setExpectedSalary("15-25K");
        ResumeProfile rp = scoringDataLoader.loadResumeProfile(rd);
        SkillRelationGraph graph = scoringDataLoader.loadRelationGraph();
        Map<Long, List<JobSkillRef>> skills = scoringDataLoader.loadJobSkillsByJob();

        List<JobDetailDTO> jobs = fetchAll();
        assertFalse(jobs.isEmpty(), "在招岗位为空");

        Map<String, List<JobDetailDTO>> bySource = jobs.stream()
                .filter(j -> j.getCity() != null && j.getCity().startsWith("广州"))
                .collect(Collectors.groupingBy(j -> j.getSource() == null ? "?" : j.getSource()));

        System.out.println("=== 广州岗位按源："
                + bySource.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue().size())
                        .collect(Collectors.joining("  ")) + " ===");

        for (String src : new String[]{"boss", "liepin"}) {
            List<JobDetailDTO> list = bySource.getOrDefault(src, Collections.emptyList());
            if (list.isEmpty()) {
                System.out.println("[" + src + "] 广州岗位 0 条，跳过");
                continue;
            }
            // 按总分取前 6 条最有代表性的（就是实际会进推荐位的那批）
            List<JobDetailDTO> top = list.stream()
                    .map(j -> new Object[]{j, score(rp, j, graph, skills)})
                    .sorted((a, b) -> ((MatchScoreResult) b[1]).getTotal().compareTo(((MatchScoreResult) a[1]).getTotal()))
                    .limit(6).map(a -> (JobDetailDTO) a[0]).collect(Collectors.toList());

            System.out.println("\n===== [" + src + "] 广州 top6（总分序）=====");
        if ("liepin".equals(src)) {
            System.out.println("----- 对照：有 JD（技能 6 条）的猎聘岗位 -----");
            for (Long jid : new Long[]{805L, 830L, 811L}) {
                JobDetailDTO j = list.stream().filter(x -> jid.equals(x.getId())).findFirst().orElse(null);
                if (j == null) { System.out.println("  job=" + jid + " 不在广州列表"); continue; }
                JobProfile jp = scoringDataLoader.buildJobProfile(j, skills);
                MatchScoreResult r = MatchScoringEngine.score(rp, jp, graph);
                System.out.printf("  job=%d 总分=%s 技能数=%d 薪资=%s%n", jid, r.getTotal(),
                        skills.getOrDefault(jid, Collections.emptyList()).size(), j.getSalaryRange());
                for (DimensionScore d : r.getDimensions()) {
                    System.out.printf("      %-10s %s/%s  %s%n", d.getKey(), d.getScore(), d.getMax(), trim(d.getReason()));
                }
            }
        }
            for (JobDetailDTO j : top) {
                JobProfile jp = scoringDataLoader.buildJobProfile(j, skills);
                MatchScoreResult r = MatchScoringEngine.score(rp, jp, graph);
                List<JobSkillRef> js = skills.getOrDefault(j.getId(), Collections.emptyList());
                System.out.printf("job=%d 总分=%s | 技能数=%d | 薪资=%s | 学历=%s | 经验=%s%n",
                        j.getId(), r.getTotal(), js.size(), j.getSalaryRange(), j.getEducationRequired(),
                        j.getExperienceRequired());
                for (DimensionScore d : r.getDimensions()) {
                    System.out.printf("    %-10s %s/%s  %s%n", d.getKey(), d.getScore(), d.getMax(),
                            trim(d.getReason()));
                }
            }
        }
    }

    private MatchScoreResult score(ResumeProfile rp, JobDetailDTO j, SkillRelationGraph g,
                                  Map<Long, List<JobSkillRef>> skills) {
        return MatchScoringEngine.score(rp, scoringDataLoader.buildJobProfile(j, skills), g);
    }

    private static String trim(String s) {
        if (s == null) return "";
        return s.length() <= 90 ? s : s.substring(0, 90) + "…";
    }

    private List<JobDetailDTO> fetchAll() {
        Map<Long, JobDetailDTO> all = new LinkedHashMap<>();
        for (int p = 1; p <= 20; p++) {
            Result<JobPageDTO> res = jobFeignClient.searchOnSaleJobs(p, PAGE_SIZE, false);
            JobPageDTO page = res == null ? null : res.getData();
            if (page == null || page.getRecords() == null || page.getRecords().isEmpty()) break;
            for (JobDetailDTO j : page.getRecords()) {
                if (j != null && j.getId() != null) all.putIfAbsent(j.getId(), j);
            }
            if (page.getRecords().size() < PAGE_SIZE) break;
        }
        return new ArrayList<>(all.values());
    }
}
