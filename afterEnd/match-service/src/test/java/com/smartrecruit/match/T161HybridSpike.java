package com.smartrecruit.match;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.feign.JobFeignClient;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.JobPageDTO;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.recall.RecallCandidateSelector;
import com.smartrecruit.match.scoring.MatchScoringEngine;
import com.smartrecruit.match.scoring.ScoringDataLoader;
import com.smartrecruit.match.scoring.SkillRelationGraph;
import com.smartrecruit.match.scoring.model.JobProfile;
import com.smartrecruit.match.scoring.model.JobSkillRef;
import com.smartrecruit.match.scoring.model.MatchScoreResult;
import com.smartrecruit.match.scoring.model.ResumeProfile;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.Normalizer;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T161 混合检索离线 spike（<b>只做实验，不进生产</b>）。
 *
 * <p>目的：回答"把 BM25 词法检索与现有五维打分做 RRF 融合，能不能把 recall@k 提上去"。
 *
 * <p><b>为什么不叫 *Test</b>：类名不带 {@code Test} 后缀 ⇒ surefire 默认 include
 * ({@code *Test.java / Test*.java / *Tests.java / *TestCase.java}) 不会命中它，
 * 日常 {@code mvn test} 不会多跑 25 秒、也不会往 DSH 的回归日志里灌一屏实验数据。
 * 需要跑时显式 {@code -Dtest=T161HybridSpike}（-Dtest 会覆盖 include 规则）。
 *
 * <p><b>口径（与 RecallEvaluator 对齐，不许自己另立一套）</b>：
 * <ul>
 *   <li>GT = {@code src/test/resources/recall-ground-truth.json}，schema = {@code cases[]}，
 *       <b>顶层只有 2 项</b>（按简历分组）：resumeId=20（广州，35 条应推）与
 *       resumeId=1（长沙，6 条应推），合计 41 = 报告里"xx/41"的分母。</li>
 *   <li>答辩报的 4/41、9/41、18/41 是 <b>采样池内（池内两段）</b>口径 —— 只在 GT 盲标过的
 *       835 个岗位里排序；<b>不是</b>全库口径（全库是 3/41、6/41、13/41）。
 *       本 spike 的 A 组必须复现 4/9/18，否则说明口径漂了，直接 fail。</li>
 *   <li>本类同时给出全库口径作为对照：生产是否值得整合看池内，线上真实表现看全库。</li>
 * </ul>
 *
 * <p><b>语料（工单指定，实测核对过）</b>：在招 1637 条，其中 {@code jd_text} 非空<b>仅 444 条</b>
 * （总 236,253 字符）。注意 {@code job.description} 不是 JD —— 它是
 * "行业：…；规模：…；招聘者：…；技能：…" 的拼接元数据，拿它当语料等于拿元数据做检索。
 * 真 JD 在 {@code job.jd_text}，而 {@code JobDetailDTO} 没有暴露这个字段
 * （Feign 侧静默丢弃），所以这里用 JdbcTemplate <b>只读</b>取一次 jd_text。
 * 这一点在整合单里必须补（否则生产路径拿不到语料）。
 *
 * <p><b>分词（零依赖）</b>：中文用 <b>字符二元组 bigram</b>（项目里没有可复用的分词器，
 * 引 ES/Lucene/jieba 违反工单约束），ASCII 按"字母数字连续段"整词。NFKC + 小写。
 *
 * <p><b>RRF</b>：{@code score(d) = Σ 1/(k + rank_i(d))}，k=60，rank 从 1 起。
 * 只把 BM25 得分 &gt; 0 的岗位放进 BM25 名次表（得分 0 = 没有任何词项证据，
 * 给它编一个名次等于往融合里灌噪声）；五维侧全量入表（每条都有分数）。
 *
 * <p>约束自查：不改 {@code MatchScoringEngine} / {@code RecallCandidateSelector}，
 * 不引新依赖，不联网，不动 DB schema（只 SELECT），不 commit。
 */
@SpringBootTest
class T161HybridSpike {

    private static final Logger log = LoggerFactory.getLogger(T161HybridSpike.class);

    private static final int[] K_VALUES = {5, 10, 20};

    /** RRF 平滑常数，工单写死 k=60（与 Cormack et al. 的原始取值一致）。 */
    private static final int RRF_K = 60;

    /** BM25 标准参数：k1 控制词频饱和，b 控制文档长度归一。 */
    private static final double BM25_K1 = 1.2;
    private static final double BM25_B = 0.75;

    private static final int ON_SALE_PAGE_SIZE = 500;

    @Autowired
    private JobFeignClient jobFeignClient;
    @Autowired
    private ScoringDataLoader scoringDataLoader;
    @Autowired
    private RecallCandidateSelector recallCandidateSelector;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void spike() throws Exception {
        JSONObject gt = loadGroundTruth("recall-ground-truth.json");
        assertNotNull(gt, "recall-ground-truth.json 不存在，spike 前提不成立");

        JSONArray cases = gt.getJSONArray("cases");
        assertNotNull(cases, "GT 缺 cases[]");
        assertTrue(cases.size() > 0, "GT cases 为空");

        // 拉岗位前先挂登录态：T51 之后 /api/job/** 白名单为空，无身份 Feign 一律 401。
        // 与 RecallEvaluator 同一套做法（用简历归属用户本人签 token，不放宽鉴权）。
        Long firstResumeId = cases.getJSONObject(0).getLong("resumeId");
        attachOwnerAuth(firstResumeId != null ? firstResumeId : 20L);

        List<JobDetailDTO> allJobs = fetchOnSaleJobs();
        assertFalse(allJobs.isEmpty(), "在招岗位为空：job-service 未启动？");
        SkillRelationGraph graph = scoringDataLoader.loadRelationGraph();
        Map<Long, List<JobSkillRef>> jobSkillsByJob = scoringDataLoader.loadJobSkillsByJob();
        Map<Long, String> jdTextById = loadJdText();
        Map<Long, String> titleById = allJobs.stream()
                .filter(j -> j.getId() != null)
                .collect(Collectors.toMap(JobDetailDTO::getId, j -> j.getTitle() == null ? "" : j.getTitle(), (a, b) -> a));

        StringBuilder out = new StringBuilder();
        int corpusWithJd = 0;
        long corpusJdChars = 0;
        for (JobDetailDTO j : allJobs) {
            String t = jdTextById.get(j.getId());
            if (t != null && !t.isBlank()) {
                corpusWithJd++;
                corpusJdChars += t.length();
            }
        }
        out.append(String.format("CORPUS onSale=%d withJd=%d jdChars=%d%n", allJobs.size(), corpusWithJd, corpusJdChars));

        // 累积计数：分母 = GT 里所有 relevantJobIds 之和（=41）
        int totalRelevant = 0;
        int[] hitA_Pool = new int[3], hitB_Pool = new int[3], hitC_Pool = new int[3];
        int[] hitA_All = new int[3], hitB_All = new int[3], hitC_All = new int[3];
        int[] binA_Pool = new int[3], binC_Pool = new int[3];
        int[] sensCW3 = new int[3], sensBJd = new int[3], sensCJd = new int[3];
        int[] sensBDesc = new int[3], sensCDesc = new int[3];

        for (int ci = 0; ci < cases.size(); ci++) {
            JSONObject c = cases.getJSONObject(ci);
            Long resumeId = c.getLong("resumeId");
            List<Long> relevant = c.getJSONArray("relevantJobIds").toJavaList(Long.class);
            Set<Long> rel = new LinkedHashSet<>(relevant);
            totalRelevant += rel.size();
            if (crelEmpty(rel)) {
                continue;
            }
            if (resumeId != null) {
                attachOwnerAuth(resumeId);
            }

            // 画像：与 RecallEvaluator 同路径（loader 从库里读技能/学历/年限，城市/薪资由 GT 灌入）
            String gtCity = c.containsKey("city") ? c.getString("city") : null;
            String gtSalary = c.containsKey("expectedSalary") ? c.getString("expectedSalary") : null;
            ResumeDTO rd = new ResumeDTO();
            rd.setId(resumeId);
            rd.setExpectedCity(gtCity);
            rd.setExpectedSalary(gtSalary);
            ResumeProfile rp = scoringDataLoader.loadResumeProfile(rd);
            List<String> qTokens = tokenize(rp.getResumeText());

            Set<Long> sampledIds = new LinkedHashSet<>(c.getJSONArray("sampledJobIds").toJavaList(Long.class));
            List<JobDetailDTO> poolJobs = allJobs.stream()
                    .filter(j -> sampledIds.contains(j.getId()))
                    .collect(Collectors.toList());

            out.append(String.format("%nCASE[%d] resumeId=%s city=%s salary=%s R=%d sampled=%d poolPresent=%d queryTokens=%d%n",
                    ci, resumeId, gtCity, gtSalary, rel.size(), sampledIds.size(), poolJobs.size(), qTokens.size()));
            int relWithJd = 0;
            for (Long r : rel) {
                String t = jdTextById.get(r);
                if (t != null && !t.isBlank()) {
                    relWithJd++;
                }
            }
            int poolWithJd = 0;
            for (JobDetailDTO j : poolJobs) {
                String t = jdTextById.get(j.getId());
                if (t != null && !t.isBlank()) {
                    poolWithJd++;
                }
            }
            out.append(String.format("  corpusDiagnostic: relWithJd=%d/%d poolWithJd=%d/%d%n",
                    relWithJd, rel.size(), poolWithJd, poolJobs.size()));

            // ---------- 池内口径（= 答辩基线口径） ----------
            List<Long> aPool = twoStageRanked(poolJobs, rp, graph, jobSkillsByJob);
            Bm25Index idxPool = Bm25Index.build(poolJobs, jdTextById, jobSkillsByJob);
            List<Long> bPool = idxPool.rank(qTokens);
            List<Long> cPool = rrf(aPool, bPool, RRF_K);

            // ---------- 全库口径（线上真实表现） ----------
            List<Long> aAll = twoStageRanked(allJobs, rp, graph, jobSkillsByJob);
            Bm25Index idxAll = Bm25Index.build(allJobs, jdTextById, jobSkillsByJob);
            List<Long> bAll = idxAll.rank(qTokens);
            List<Long> cAll = rrf(aAll, bAll, RRF_K);

            // ---------- 敏感性：只用于归因，非工单口径 ----------
            // S1 加权 RRF（五维权重 3:1）——回答"是不是等权把强排序器拖下水了"
            List<Long> cPoolW3 = rrfWeighted(aPool, bPool, RRF_K, 3.0, 1.0);
            // S2 只用"有 JD 的岗位"建 BM25 索引——回答"语料太薄是不是主因"
            List<JobDetailDTO> poolJdJobs = poolJobs.stream()
                    .filter(j -> {
                        String t = jdTextById.get(j.getId());
                        return t != null && !t.isBlank();
                    })
                    .collect(Collectors.toList());
            Bm25Index idxPoolJd = Bm25Index.build(poolJdJobs, jdTextById, jobSkillsByJob);
            List<Long> bPoolJd = idxPoolJd.rank(qTokens);
            List<Long> cPoolJd = rrf(aPool, bPoolJd, RRF_K);
            // S3 对照组：语料 = title + description(元数据) + 技能，覆盖 100%，用来排除
            //    "BM25 弱是因为你只用了 18% 有 JD 的那批" 这个解释
            Bm25Index idxPoolDesc = Bm25Index.build(poolJobs, jdTextById, jobSkillsByJob, true);
            List<Long> bPoolDesc = idxPoolDesc.rank(qTokens);
            List<Long> cPoolDesc = rrf(aPool, bPoolDesc, RRF_K);
            out.append("  SENS  ").append(probe("C(wA=3)", cPoolW3, rel, sensCW3)).append('\n');
            out.append("  SENS  ").append(probe("B(jdOnly)", bPoolJd, rel, sensBJd)).append('\n');
            out.append("  SENS  ").append(probe("C(jdOnly)", cPoolJd, rel, sensCJd)).append('\n');
            out.append("  SENS  ").append(probe("B(+desc)", bPoolDesc, rel, sensBDesc)).append('\n');
            out.append("  SENS  ").append(probe("C(+desc)", cPoolDesc, rel, sensCDesc)).append('\n');

            out.append("  POOL  ").append(line("A", aPool, rel, hitA_Pool, binA_Pool)).append('\n');
            out.append("  POOL  ").append(line("B", bPool, rel, hitB_Pool, null)).append('\n');
            out.append("  POOL  ").append(line("C", cPool, rel, hitC_Pool, binC_Pool)).append('\n');
            out.append("  ALL   ").append(line("A", aAll, rel, hitA_All, null)).append('\n');
            out.append("  ALL   ").append(line("B", bAll, rel, hitB_All, null)).append('\n');
            out.append("  ALL   ").append(line("C", cAll, rel, hitC_All, null)).append('\n');

            // 机制取证：RRF 的候选集是 A∪B，而 A 已经过召回层（城市/技能）过滤。
            // B 不看这些字段 ⇒ 召回层否掉的岗位会经 B 重新进入融合名次表，甚至进 top20。
            Set<Long> aPoolSet = new HashSet<>(aPool);
            int rescuedInC = 0;
            for (Long id : topN(cPool, 20)) {
                if (!aPoolSet.contains(id)) {
                    rescuedInC++;
                }
            }
            int rescuedInB = 0;
            for (Long id : topN(bPool, 20)) {
                if (!aPoolSet.contains(id)) {
                    rescuedInB++;
                }
            }
            Set<Long> bPoolSet = new HashSet<>(bPool);
            out.append(String.format("  MECH  A_depth=%d B_depth=%d C_depth=%d A∩B=%d B_only=%d | Ctop20_RESCUED=%d Btop20_RESCUED=%d%n",
                    aPool.size(), bPool.size(), cPool.size(),
                    (int) aPool.stream().filter(bPoolSet::contains).count(),
                    (int) bPool.stream().filter(x -> !aPoolSet.contains(x)).count(),
                    rescuedInC, rescuedInB));

            // ---------- 逐 case 命中差异（工单要求：不许只报总数） ----------
            for (int ki = 0; ki < K_VALUES.length; ki++) {
                int k = K_VALUES[ki];
                out.append(String.format("  DIFF-POOL @%d  A->C new=%s lost=%s | A->B new=%s lost=%s%n",
                        k,
                        fmtIds(diff(topN(cPool, k), topN(aPool, k), rel), titleById),
                        fmtIds(diff(topN(aPool, k), topN(cPool, k), rel), titleById),
                        fmtIds(diff(topN(bPool, k), topN(aPool, k), rel), titleById),
                        fmtIds(diff(topN(aPool, k), topN(bPool, k), rel), titleById)));
            }
            for (int ki = 0; ki < K_VALUES.length; ki++) {
                int k = K_VALUES[ki];
                out.append(String.format("  DIFF-ALL  @%d  A->C new=%s lost=%s%n",
                        k,
                        fmtIds(diff(topN(cAll, k), topN(aAll, k), rel), titleById),
                        fmtIds(diff(topN(aAll, k), topN(cAll, k), rel), titleById)));
            }
            out.append(String.format("  TOP20 A=%s%n", topN(aPool, 20)));
            out.append(String.format("  TOP20 B=%s%n", topN(bPool, 20)));
            out.append(String.format("  TOP20 C=%s%n", topN(cPool, 20)));
            out.append(String.format("  REL    =%s%n", rel));
        }

        StringBuilder sum = new StringBuilder();
        sum.append(String.format("%n=== SUMMARY totalRelevant=%d ===%n", totalRelevant));
        for (int ki = 0; ki < K_VALUES.length; ki++) {
            sum.append(String.format("POOL @%-2d A=%d/%d B=%d/%d C=%d/%d   (caseHit A=%d C=%d)%n",
                    K_VALUES[ki], hitA_Pool[ki], totalRelevant, hitB_Pool[ki], totalRelevant, hitC_Pool[ki], totalRelevant,
                    binA_Pool[ki], binC_Pool[ki]));
        }
        for (int ki = 0; ki < K_VALUES.length; ki++) {
            sum.append(String.format("ALL  @%-2d A=%d/%d B=%d/%d C=%d/%d%n",
                    K_VALUES[ki], hitA_All[ki], totalRelevant, hitB_All[ki], totalRelevant, hitC_All[ki], totalRelevant));
        }
        for (int ki = 0; ki < K_VALUES.length; ki++) {
            sum.append(String.format("SENS @%-2d C(wA=3)=%d/%d B(jdOnly)=%d/%d C(jdOnly)=%d/%d B(+desc)=%d/%d C(+desc)=%d/%d%n",
                    K_VALUES[ki], sensCW3[ki], totalRelevant, sensBJd[ki], totalRelevant,
                    sensCJd[ki], totalRelevant, sensBDesc[ki], totalRelevant, sensCDesc[ki], totalRelevant));
        }
        out.append(sum);

        log.info("\n[T161-HYBRID-SPIKE]\n" + out);

        String outPath = System.getProperty("t161.out", "target/t161-spike.txt");
        Files.writeString(Paths.get(outPath), out.toString(), StandardCharsets.UTF_8);
        log.info("[T161] raw output written to {}", Paths.get(outPath).toAbsolutePath());

        // 口径守卫：A 组必须等于答辩基线 4/9/18，否则说明 GT 或口径已变，spike 结论无效
        assertEquals(4, hitA_Pool[0], "池内 A@5 与基线 4/41 不一致：口径已漂，spike 前提不成立");
        assertEquals(9, hitA_Pool[1], "池内 A@10 与基线 9/41 不一致：口径已漂，spike 前提不成立");
        assertEquals(18, hitA_Pool[2], "池内 A@20 与基线 18/41 不一致：口径已漂，spike 前提不成立");
    }

    // ------------------------------------------------------------------ 排序

    /** 五维两段排序（召回过滤 + 总分降序，同分按 jobId 升序保证可复现）——与 RecallEvaluator 逐字同逻辑。 */
    private List<Long> twoStageRanked(List<JobDetailDTO> jobs, ResumeProfile rp, SkillRelationGraph g,
                                      Map<Long, List<JobSkillRef>> skillMap) {
        List<Object[]> scored = new ArrayList<>();
        for (JobDetailDTO job : jobs) {
            JobProfile jp = scoringDataLoader.buildJobProfile(job, skillMap);
            if (!recallCandidateSelector.isCandidate(rp, jp)) {
                continue;
            }
            MatchScoreResult r = MatchScoringEngine.score(rp, jp, g);
            scored.add(new Object[]{job.getId(), r.getTotal()});
        }
        scored.sort((a, b) -> {
            int cmp = ((BigDecimal) b[1]).compareTo((BigDecimal) a[1]);
            return cmp != 0 ? cmp : Long.compare((Long) a[0], (Long) b[0]);
        });
        return scored.stream().map(x -> (Long) x[0]).collect(Collectors.toList());
    }

    /** RRF 融合：两个名次表 → 一个融合名次表。 */
    static List<Long> rrf(List<Long> a, List<Long> b, int k) {
        Map<Long, Double> fused = new HashMap<>();
        for (int i = 0; i < a.size(); i++) {
            fused.merge(a.get(i), 1.0 / (k + i + 1), Double::sum);
        }
        for (int i = 0; i < b.size(); i++) {
            fused.merge(b.get(i), 1.0 / (k + i + 1), Double::sum);
        }
        List<Long> out = new ArrayList<>(fused.keySet());
        out.sort((x, y) -> {
            int cmp = Double.compare(fused.get(y), fused.get(x));
            return cmp != 0 ? cmp : Long.compare(x, y);
        });
        return out;
    }

    /** 加权 RRF（只用于敏感性归因，工单口径是等权 k=60）。 */
    static List<Long> rrfWeighted(List<Long> a, List<Long> b, int k, double wa, double wb) {
        Map<Long, Double> fused = new HashMap<>();
        for (int i = 0; i < a.size(); i++) {
            fused.merge(a.get(i), wa / (k + i + 1), Double::sum);
        }
        for (int i = 0; i < b.size(); i++) {
            fused.merge(b.get(i), wb / (k + i + 1), Double::sum);
        }
        List<Long> out = new ArrayList<>(fused.keySet());
        out.sort((x, y) -> {
            int cmp = Double.compare(fused.get(y), fused.get(x));
            return cmp != 0 ? cmp : Long.compare(x, y);
        });
        return out;
    }

    // ------------------------------------------------------------------ BM25

    /**
     * 零依赖 BM25 倒排索引。
     *
     * <p>为什么自己写而不是引 Lucene：工单明确禁止引分词/检索库；这里只需要
     * "语料级 idf + 文档长度归一"两件事，50 行足够，也便于答辩讲清每一步。
     */
    static final class Bm25Index {
        private final int n;
        private final int[] lens;
        private final double avgdl;
        private final Map<String, List<int[]>> postings; // term -> [(docIdx, tf)]
        private final List<Long> ids;

        private Bm25Index(List<Long> ids, int[] lens, Map<String, List<int[]>> postings) {
            this.ids = ids;
            this.n = ids.size();
            this.lens = lens;
            long sum = 0;
            for (int l : lens) {
                sum += l;
            }
            this.avgdl = n == 0 ? 0 : (double) sum / n;
            this.postings = postings;
        }

        static Bm25Index build(List<JobDetailDTO> jobs,
                              Map<Long, String> jdTextById,
                              Map<Long, List<JobSkillRef>> skillMap) {
            return build(jobs, jdTextById, skillMap, false);
        }

        /**
         * @param includeDesc 是否把 {@code job.description} 也拼进语料。
         *                    默认 false（它是元数据不是 JD）；true 只用于对照组
         *                    "用 100% 覆盖率但语义更脏的字段当语料会不会反而更好"。
         */
        static Bm25Index build(List<JobDetailDTO> jobs,
                              Map<Long, String> jdTextById,
                              Map<Long, List<JobSkillRef>> skillMap,
                              boolean includeDesc) {
            List<Long> ids = new ArrayList<>(jobs.size());
            int[] lens = new int[jobs.size()];
            Map<String, List<int[]>> postings = new HashMap<>();
            for (int d = 0; d < jobs.size(); d++) {
                JobDetailDTO j = jobs.get(d);
                ids.add(j.getId());
                List<String> toks = tokenize(docText(j, jdTextById.get(j.getId()), skillMap.get(j.getId()), includeDesc));
                lens[d] = toks.size();
                Map<String, Integer> tf = new HashMap<>();
                for (String t : toks) {
                    tf.merge(t, 1, Integer::sum);
                }
                for (Map.Entry<String, Integer> e : tf.entrySet()) {
                    postings.computeIfAbsent(e.getKey(), x -> new ArrayList<>())
                            .add(new int[]{d, e.getValue()});
                }
            }
            return new Bm25Index(ids, lens, postings);
        }

        /** 只返回得分 &gt; 0 的岗位（得分 0 = 无任何词项证据，不参与融合名次）。 */
        List<Long> rank(List<String> qTokens) {
            double[] s = new double[n];
            Set<String> seen = new HashSet<>();
            for (String t : qTokens) {
                if (!seen.add(t)) {
                    continue; // 查询侧按二值处理，重复词项不再加权
                }
                List<int[]> p = postings.get(t);
                if (p == null) {
                    continue;
                }
                double idf = Math.log(1.0 + (n - p.size() + 0.5) / (p.size() + 0.5));
                for (int[] pi : p) {
                    int d = pi[0];
                    int tf = pi[1];
                    s[d] += idf * tf * (BM25_K1 + 1)
                            / (tf + BM25_K1 * (1 - BM25_B + BM25_B * lens[d] / avgdl));
                }
            }
            List<Integer> idx = new ArrayList<>();
            for (int d = 0; d < n; d++) {
                if (s[d] > 0) {
                    idx.add(d);
                }
            }
            idx.sort((x, y) -> {
                int cmp = Double.compare(s[y], s[x]);
                return cmp != 0 ? cmp : Long.compare(ids.get(x), ids.get(y));
            });
            return idx.stream().map(ids::get).collect(Collectors.toList());
        }

        private static String docText(JobDetailDTO j, String jdText, List<JobSkillRef> skills, boolean includeDesc) {
            StringBuilder sb = new StringBuilder();
            if (j.getTitle() != null) {
                sb.append(j.getTitle()).append(' ');
            }
            // 注意：默认不用 j.getDescription() —— 那是"行业/规模/招聘者/技能"的元数据拼接，不是 JD
            if (includeDesc && j.getDescription() != null) {
                sb.append(j.getDescription()).append(' ');
            }
            if (jdText != null) {
                sb.append(jdText).append(' ');
            }
            if (skills != null) {
                for (JobSkillRef r : skills) {
                    if (r.getSkillName() != null) {
                        sb.append(r.getSkillName()).append(' ');
                    }
                }
            }
            return sb.toString();
        }
    }

    /**
     * 零依赖分词：NFKC + 小写；CJK 连续段切 <b>字符 bigram</b>（单字段保留单字），
     * ASCII 字母数字连续段整词。
     *
     * <p>为什么是 bigram：项目里没有分词器，引库违反工单约束；中文 bigram 不需要词典，
     * 召回上界接近"任意二字词"，对"Java开发/后端开发"这类专业词反而比通用词典更稳。
     * 代价：同义改写（如"云原生"vs"容器化"）完全接不上，词法检索本来也接不上。
     */
    static List<String> tokenize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (isCjk(c)) {
                int j = i;
                while (j < n && isCjk(s.charAt(j))) {
                    j++;
                }
                if (j - i == 1) {
                    out.add(s.substring(i, j));
                } else {
                    for (int p = i; p + 1 < j; p++) {
                        out.add(s.substring(p, p + 2));
                    }
                }
                i = j;
            } else if (Character.isLetterOrDigit(c)) {
                int j = i;
                while (j < n && Character.isLetterOrDigit(s.charAt(j)) && !isCjk(s.charAt(j))) {
                    j++;
                }
                String tok = s.substring(i, j);
                if (tok.length() >= 2) {
                    out.add(tok);
                }
                i = j;
            } else {
                i++;
            }
        }
        return out;
    }

    private static boolean isCjk(char c) {
        return (c >= 0x4E00 && c <= 0x9FFF)      // CJK 统一表意
                || (c >= 0x3400 && c <= 0x4DBF)  // 扩展 A
                || (c >= 0xF900 && c <= 0xFAFF)  // 兼容表意
                || (c >= 0x3040 && c <= 0x30FF); // 假名（岗位名里偶发）
    }

    // ------------------------------------------------------------------ 工具

    private static boolean crelEmpty(Set<Long> rel) {
        return rel.isEmpty();
    }

    /** 敏感性变体用：只统计、不写二进制命中，累积进 acc。 */
    private String probe(String tag, List<Long> ranked, Set<Long> rel, int[] acc) {
        StringBuilder sb = new StringBuilder(String.format("%-10s", tag));
        for (int ki = 0; ki < K_VALUES.length; ki++) {
            int hit = intersectCount(topN(ranked, K_VALUES[ki]), rel);
            acc[ki] += hit;
            sb.append(String.format(" @%d=%d", K_VALUES[ki], hit));
        }
        return sb.append(String.format("  depth=%d", ranked.size())).toString();
    }

    private String line(String tag, List<Long> ranked, Set<Long> rel, int[] acc, int[] binAcc) {
        StringBuilder sb = new StringBuilder(String.format("%s hits", tag));
        for (int ki = 0; ki < K_VALUES.length; ki++) {
            int k = K_VALUES[ki];
            Set<Long> top = topN(ranked, k);
            int hit = intersectCount(top, rel);
            acc[ki] += hit;
            sb.append(String.format(" @%d=%d", k, hit));
            if (binAcc != null) {
                if (!Collections.disjoint(top, rel)) {
                    binAcc[ki]++;
                }
            }
        }
        sb.append(String.format("  depth=%d", ranked.size()));
        return sb.toString();
    }

    private static Set<Long> topN(List<Long> ranked, int n) {
        return new LinkedHashSet<>(ranked.subList(0, Math.min(n, ranked.size())));
    }

    private static int intersectCount(Set<Long> a, Set<Long> b) {
        int c = 0;
        for (Long x : a) {
            if (b.contains(x)) {
                c++;
            }
        }
        return c;
    }

    /** a 中属于 rel 且不在 b 里的 id（= 新命中）；反向调一次就是丢失。 */
    private static List<Long> diff(Set<Long> a, Set<Long> b, Set<Long> rel) {
        List<Long> out = new ArrayList<>();
        for (Long x : a) {
            if (rel.contains(x) && !b.contains(x)) {
                out.add(x);
            }
        }
        return out;
    }

    private static String fmtIds(List<Long> ids, Map<Long, String> titleById) {
        if (ids.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            Long id = ids.get(i);
            sb.append(id).append('(').append(titleById.getOrDefault(id, "?")).append(')');
        }
        return sb.append(']').toString();
    }

    // ------------------------------------------------------------------ 环境装配（与 RecallEvaluator 同源）

    private void attachOwnerAuth(Long resumeId) {
        Long userId = jdbcTemplate.queryForObject("SELECT user_id FROM resume WHERE id = ?", Long.class, resumeId);
        String username = jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
        String role = String.valueOf(jdbcTemplate.queryForObject("SELECT role FROM sys_user WHERE id = ?", Integer.class, userId));
        String token = JwtUtils.generateToken(userId, username, role);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + token);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private Map<Long, String> loadJdText() {
        Map<Long, String> map = new HashMap<>();
        // 只读一次全量 JD；job.description 不是 JD（见类注释），必须取 jd_text
        jdbcTemplate.query("SELECT id, jd_text FROM job WHERE jd_text IS NOT NULL AND CHAR_LENGTH(TRIM(jd_text)) > 0",
                rs -> {
                    map.put(rs.getLong("id"), rs.getString("jd_text"));
                });
        return map;
    }

    private JSONObject loadGroundTruth(String resource) {
        try {
            ClassPathResource res = new ClassPathResource(resource);
            if (!res.exists()) {
                return null;
            }
            try (InputStream in = res.getInputStream()) {
                return JSON.parseObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            log.warn("读取 ground truth 失败：{}", e.getMessage());
            return null;
        }
    }

    private List<JobDetailDTO> fetchOnSaleJobs() {
        Map<Long, JobDetailDTO> all = new LinkedHashMap<>();
        for (int pageNo = 1; pageNo <= 20; pageNo++) {
            Result<JobPageDTO> result = jobFeignClient.searchOnSaleJobs(pageNo, ON_SALE_PAGE_SIZE, false);
            JobPageDTO page = result == null ? null : result.getData();
            if (page == null || page.getRecords() == null || page.getRecords().isEmpty()) {
                break;
            }
            for (JobDetailDTO j : page.getRecords()) {
                if (j != null && j.getId() != null) {
                    all.putIfAbsent(j.getId(), j);
                }
            }
            if (page.getRecords().size() < ON_SALE_PAGE_SIZE) {
                break;
            }
        }
        return new ArrayList<>(all.values());
    }
}
