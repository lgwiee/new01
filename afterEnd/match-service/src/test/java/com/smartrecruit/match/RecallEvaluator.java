package com.smartrecruit.match;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.dto.RecommendItem;
import com.smartrecruit.match.dto.RecommendRequest;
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
import com.smartrecruit.match.service.MatchService;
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
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T87 recall@k 离线评测（答辩要报的那个数就来自这里）。
 *
 * <p><b>可读写前提</b>：依赖 job-service（拉在招岗位）、MySQL（读简历/技能）、Nacos 在线——
 * 因为 {@link MatchServiceImpl#recommend} 与 {@link JobFeignClient} 都在用这些。
 * 本测试在"服务都起"的环境里跑；若 ground truth 尚未盲标或为空，则跳过（不报错）。
 *
 * <p><b>评测口径（与用户约定，防止伪造）</b>：
 * <ul>
 *   <li>ground truth 是<b>盲标</b>的（DSH 不看 MatchScoringEngine 输出），存在
 *       {@code src/test/resources/recall-ground-truth.json}，schema = cases[].resumeId → relevantJobIds。</li>
 *   <li>对每条查询同时算三条线：① 单段基线（全库打分取 top-k）② 两段重建（召回+打分取 top-k）
 *       ③ 生产真实路径（直接调 {@code recommend}）。</li>
 *   <li>报告保留<b>原值</b>（命中 X/N），不四舍五入；recall@k 同时报"全局命中率"与"命中多少条查询"。</li>
 * </ul>
 *
 * <p><b>重要纠正</b>：两段式打分的岗位集合是单段的<b>子集</b>，所以两段式的 recall@k
 * <b>不可能高于</b>单段——它只能"不丢该推的"。因此判据 C3 不写成"两段≥单段"，
 * 正确守卫是 <b>C2</b>：单段 top-10 中属于标注应推的岗位，两段 top-10 必须还在。
 * 答辩报的数 = 两段式的 recall@k（系统真实召回），并附单段作对照。
 *
 * <p><b>两个必须做对的细节（本轮修掉的两个坑）</b>：
 * <ol>
 *   <li><b>要带身份</b>：T51 之后 {@code /api/job/**} 一律要求登录，白名单为空。
 *       本测试在裸 Spring 上下文里调 Feign，没有请求上下文 ⇒ FeignAuthPropagationInterceptor
 *       拿不到 token ⇒ job-service 返回 401。这里用<b>简历归属用户本人</b>（从 {@code resume.user_id}
 *       查出来）签一个真实 token 塞进 {@code RequestContextHolder}，让拦截器正常透传。
 *       <b>没有放宽任何鉴权</b>：仍是"本人 token 走本人链路"，与生产完全一致。</li>
 *   <li><b>简历画像要带城市</b>：{@link ScoringDataLoader#loadResumeProfile} 的期望城市取自
 *       {@code ResumeDTO.expectedCity}。之前测试里只 set 了 id ⇒ 城市为 null ⇒
 *       召回层的"城市信号"整条失效，等于拿一个残缺画像去评测。现在从 ground truth 的
 *       {@code resume.city / expectedSalary} 灌进去（与库里 {@code resume} 表一致）。</li>
 * </ol>
 */
@SpringBootTest
class RecallEvaluator {

    private static final Logger log = LoggerFactory.getLogger(RecallEvaluator.class);

    private static final int[] K_VALUES = {5, 10, 20};

    /** fixture 场景没有真实 resumeId 时，借用真实简历 20 的归属用户当"读者身份"（只读在招岗位）。 */
    private static final long FIXTURE_AUTH_RESUME_ID = 20L;
    private static final int ON_SALE_PAGE_SIZE = 500;

    /**
     * 生产默认单次推荐条数（与 {@code MatchServiceImpl#DEFAULT_RECOMMEND_LIMIT} 对齐）。
     *
     * <p><b>为什么不能像上一版那样传 1000</b>：{@code recallFloor = max(limit, 20) * 3}，
     * limit=1000 ⇒ 下限 3000 &gt; 全库 333 ⇒ <b>C4 回退必然触发</b>，生产路径直接退化成单段，
     * 两段式就被"自己测没了"。要测两段式，limit 必须取生产真实值 20。
     */
    private static final int PRODUCTION_LIMIT = Integer.getInteger("t87.productionLimit", 20);

    @Autowired
    private MatchService matchService;
    @Autowired
    private JobFeignClient jobFeignClient;
    @Autowired
    private ScoringDataLoader scoringDataLoader;
    @Autowired
    private RecallCandidateSelector recallCandidateSelector;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void recallAtK() {
        // 两套 GT：真实简历（默认）/ 画像 fixture（-Dt87.fixtures=true，不落库、不进 UI）
        boolean useFixtures = Boolean.getBoolean("t87.fixtures");
        JSONObject gt = loadGroundTruth(useFixtures ? "recall-fixtures.json" : "recall-ground-truth.json");
        if (gt == null) {
            log.warn("recall-ground-truth.json 不存在，跳过 recall@k 评测（等 DSH 盲标后重跑）");
            return;
        }
        JSONArray cases = gt.getJSONArray("cases");
        if (cases == null || cases.isEmpty()) {
            log.warn("cases 为空，跳过 recall@k 评测");
            return;
        }

        JSONObject resumeMeta = gt.getJSONObject("resume") == null ? new JSONObject() : gt.getJSONObject("resume");

        // 拉岗位之前必须先挂上登录态：/api/job/** 要求登录（T51，白名单为空），
        // 没有身份 Feign 一律 401 —— 这也是上一版跑挂的直接原因。
        // fixture 场景没有真实 resumeId，就借用真实简历 20 的归属用户当"读者身份"（只读在招岗位）。
        Long firstResumeId = cases.getJSONObject(0).getLong("resumeId");
        attachOwnerAuth(firstResumeId != null ? firstResumeId : FIXTURE_AUTH_RESUME_ID);

        // 全库岗位 + 关系图 + 岗位技能，评测内只取一次（与生产 recommend 同源）
        List<JobDetailDTO> allJobs = fetchOnSaleJobs();
        assertFalse(allJobs.isEmpty(), "在招岗位为空：job-service 是否未启动？");
        SkillRelationGraph graph = scoringDataLoader.loadRelationGraph();
        Map<Long, List<JobSkillRef>> jobSkillsByJob = scoringDataLoader.loadJobSkillsByJob();

        int queries = cases.size();
        int[] singleHits = new int[K_VALUES.length];
        int[] twoHits = new int[K_VALUES.length];
        int[] prodHits = new int[K_VALUES.length];
        int[] singleBinary = new int[K_VALUES.length];
        int[] twoBinary = new int[K_VALUES.length];
        int[] poolSingleHits = new int[K_VALUES.length];
        int[] poolTwoHits = new int[K_VALUES.length];
        int totalRelevant = 0;
        boolean c2Ok = true;
        List<String> c2Violations = new ArrayList<>();
        int poolKept = -1;
        int poolTotal = -1;
        // n>=2 时每条画像的召回池不同（城市/技能不同），所以记录区间，别只报最后一条
        int poolKeptMin = Integer.MAX_VALUE;
        int poolKeptMax = -1;
        boolean c4Fallback = false;
        int recallFloor = PRODUCTION_LIMIT * 3;

        StringBuilder detail = new StringBuilder();

        for (int i = 0; i < queries; i++) {
            JSONObject c = cases.getJSONObject(i);
            Long resumeId = c.getLong("resumeId");
            JSONObject profileSpec = c.getJSONObject("profile");
            String caseLabel = resumeId != null ? ("resumeId=" + resumeId) : ("fixture=" + c.getString("fixtureId"));
            List<Long> relevant = c.getJSONArray("relevantJobIds").toJavaList(Long.class);
            Set<Long> relevantSet = new LinkedHashSet<>(relevant);
            totalRelevant += relevantSet.size();
            if (relevantSet.isEmpty()) {
                continue;
            }

            // ---- 带身份：用简历归属用户本人的 token 走正常 Feign 透传（不放宽鉴权） ----
            // fixture 没有归属用户，复用开头那次登录态（只读在招岗位）。
            if (resumeId != null) {
                attachOwnerAuth(resumeId);
            }

            // 简历画像：loader 按 resumeId 从库里取技能/学历/年限（与生产同路径）；
            // 期望城市/薪资由 ground truth 灌入（库里 resume 表同值），否则召回层缺城市信号。
            // n>=2 时每条 case 城市不同（如 resume1=长沙 / resume20=广州），必须逐条读取；
            // 缺少时回退顶层 resume 块（兼容旧单简历 GT）。
            String gtCity = c.containsKey("city") ? c.getString("city") : resumeMeta.getString("city");
            String gtSalary = c.containsKey("expectedSalary") ? c.getString("expectedSalary") : resumeMeta.getString("expectedSalary");
            ResumeDTO rd = new ResumeDTO();
            rd.setId(resumeId);
            ResumeProfile resumeProfile;
            if (profileSpec != null) {
                // 画像 fixture：直接从 JSON 构造画像，不读 DB（不落库、不进 UI、不冒充真实用户）
                resumeProfile = buildFixtureProfile(profileSpec);
            } else {
                rd.setExpectedCity(gtCity);
                rd.setExpectedSalary(gtSalary);
                resumeProfile = scoringDataLoader.loadResumeProfile(rd);
            }

            // 召回池规模（判据 C4 用得上）：全库里有多少岗位过了召回层
            poolTotal = allJobs.size();
            poolKept = 0;
            for (JobDetailDTO job : allJobs) {
                JobProfile jp = scoringDataLoader.buildJobProfile(job, jobSkillsByJob);
                if (recallCandidateSelector.isCandidate(resumeProfile, jp)) {
                    poolKept++;
                }
            }
            c4Fallback = poolKept < recallFloor || c4Fallback;
            poolKeptMin = Math.min(poolKeptMin, poolKept);
            poolKeptMax = Math.max(poolKeptMax, poolKept);

            // ① 单段基线：对所有岗位打分取 top-K（最大 k）
            List<Long> singleTopK = scoreTopK(allJobs, resumeProfile, graph, jobSkillsByJob, K_VALUES[K_VALUES.length - 1]);
            // ② 两段（评测内重建）：召回 + 打分取 top-K
            List<Long> twoReconstructedTopK = scoreTwoStageTopK(allJobs, resumeProfile, graph, jobSkillsByJob, K_VALUES[K_VALUES.length - 1]);
            // ③ 两段（生产真实路径）：直接调 recommend()，limit 取生产真实值
            //    fixture 不入库 ⇒ 生产路径不适用（它要按 resumeId 从库里读简历）
            List<Long> twoProductionTopK = resumeId == null
                    ? Collections.emptyList()
                    : productionTopK(rd, PRODUCTION_LIMIT);

            // 一致性（信息性，不致命）：生产两段 top-K 应与评测重建一致
            if (resumeId != null) {
                Set<Long> prodSet = new LinkedHashSet<>(twoProductionTopK);
                Set<Long> reconSet = new LinkedHashSet<>(topN(twoReconstructedTopK, PRODUCTION_LIMIT));
                if (!prodSet.equals(reconSet)) {
                    log.warn("resumeId={} 生产两段 top-{} 与评测重建不一致：生产{} 重建{}",
                            resumeId, PRODUCTION_LIMIT, prodSet, reconSet);
                }
            }

            int[] qSingle = new int[K_VALUES.length];
            int[] qTwo = new int[K_VALUES.length];
            for (int ki = 0; ki < K_VALUES.length; ki++) {
                int k = K_VALUES[ki];
                Set<Long> sTop = topN(singleTopK, k);
                Set<Long> tTop = topN(twoReconstructedTopK, k);
                Set<Long> pTop = topN(twoProductionTopK, k);
                qSingle[ki] = intersectCount(sTop, relevantSet);
                qTwo[ki] = intersectCount(tTop, relevantSet);
                singleHits[ki] += qSingle[ki];
                twoHits[ki] += qTwo[ki];
                prodHits[ki] += intersectCount(pTop, relevantSet);
                if (!Collections.disjoint(sTop, relevantSet)) {
                    singleBinary[ki]++;
                }
                if (!Collections.disjoint(tTop, relevantSet)) {
                    twoBinary[ki]++;
                }

                // 判据 C2：单段 top-10 中属于应推的岗位，两段 top-10 必须还在
                if (k == 10) {
                    Set<Long> s10 = topN(singleTopK, 10);
                    Set<Long> t10 = topN(twoReconstructedTopK, 10);
                    for (Long rel : relevantSet) {
                        if (s10.contains(rel) && !t10.contains(rel)) {
                            c2Ok = false;
                            c2Violations.add(String.format("%s 应推岗位 %d 在单段top10但两段top10缺失", caseLabel, rel));
                        }
                    }
                }
            }

            // ④ 采样池内对照口径：只在被盲标的那批岗位里排序。
            // 为什么还要这一组：ground truth 只标了 40 个岗位，而 ①② 是在全库 333 上排的，
            // top-20 里会混进"没标过的岗位"（它们可能也是应推，只是没人标），
            // 这会系统性压低 recall@k。池内口径衡量的是"排序质量"，全库口径衡量的是"线上真实表现"。
            Set<Long> sampled = new LinkedHashSet<>(c.getJSONArray("sampledJobIds").toJavaList(Long.class));
            List<JobDetailDTO> sampledJobs = allJobs.stream()
                    .filter(j -> sampled.contains(j.getId()))
                    .collect(Collectors.toList());
            int poolKeptInSample = 0;
            for (JobDetailDTO job : sampledJobs) {
                JobProfile jp = scoringDataLoader.buildJobProfile(job, jobSkillsByJob);
                if (recallCandidateSelector.isCandidate(resumeProfile, jp)) {
                    poolKeptInSample++;
                }
            }
            List<Long> singleInPool = scoreTopK(sampledJobs, resumeProfile, graph, jobSkillsByJob, K_VALUES[K_VALUES.length - 1]);
            List<Long> twoInPool = scoreTwoStageTopK(sampledJobs, resumeProfile, graph, jobSkillsByJob, K_VALUES[K_VALUES.length - 1]);
            int[] qPoolSingle = new int[K_VALUES.length];
            int[] qPoolTwo = new int[K_VALUES.length];
            for (int ki = 0; ki < K_VALUES.length; ki++) {
                int k = K_VALUES[ki];
                qPoolSingle[ki] = intersectCount(topN(singleInPool, k), relevantSet);
                qPoolTwo[ki] = intersectCount(topN(twoInPool, k), relevantSet);
                poolSingleHits[ki] += qPoolSingle[ki];
                poolTwoHits[ki] += qPoolTwo[ki];
            }

            int R = relevantSet.size();

            // ⑤ 分源口径（GT v3 的 detail 带 source）：
            //    "全池" = 在全部在招岗位里排序，看该源的应推进了前 k 几条；
            //    "源内" = 只在该源岗位里排序（回答"如果只接这一个源，排序能命中几条"）。
            Map<String, Set<Long>> relBySource = new LinkedHashMap<>();
            JSONArray detailArr = c.getJSONArray("detail");
            if (detailArr != null) {
                for (int di = 0; di < detailArr.size(); di++) {
                    JSONObject d = detailArr.getJSONObject(di);
                    if (d.getBooleanValue("relevant")) {
                        relBySource.computeIfAbsent(d.getString("source"), x -> new LinkedHashSet<>())
                                .add(d.getLong("jobId"));
                    }
                }
            }
            for (Map.Entry<String, Set<Long>> e : relBySource.entrySet()) {
                String src = e.getKey();
                Set<Long> relSrc = e.getValue();
                List<JobDetailDTO> srcJobs = allJobs.stream()
                        .filter(j -> src.equals(j.getSource()))
                        .collect(Collectors.toList());
                List<Long> twoInSrc = scoreTwoStageTopK(srcJobs, resumeProfile, graph, jobSkillsByJob,
                        K_VALUES[K_VALUES.length - 1]);
                StringBuilder sb = new StringBuilder();
                for (int ki = 0; ki < K_VALUES.length; ki++) {
                    int k = K_VALUES[ki];
                    sb.append(String.format(" @%d 全池%d/%d 源内%d/%d", k,
                            intersectCount(topN(twoReconstructedTopK, k), relSrc), relSrc.size(),
                            intersectCount(topN(twoInSrc, k), relSrc), relSrc.size()));
                }
                detail.append(String.format("分源 %s（岗位%d）:%s%n", src, srcJobs.size(), sb));
            }

            detail.append(String.format(
                    "%s 单条 recall@k: 单段 %d/%d %d/%d %d/%d | 两段 %d/%d %d/%d %d/%d | 池内两段 %d/%d %d/%d %d/%d%n",
                    caseLabel,
                    qSingle[0], R, qSingle[1], R, qSingle[2], R,
                    qTwo[0], R, qTwo[1], R, qTwo[2], R,
                    qPoolTwo[0], R, qPoolTwo[1], R, qPoolTwo[2], R));

            detail.append(String.format("%n--- %s ---%n", caseLabel));
            detail.append(String.format("采样池内：池大小=%d  召回保留=%d  单段top20=%s  两段top20=%s%n",
                    sampledJobs.size(), poolKeptInSample, topN(singleInPool, 20), topN(twoInPool, 20)));
            detail.append(String.format("单段 top20 = %s%n", topN(singleTopK, 20)));
            detail.append(String.format("两段 top20 = %s%n", topN(twoReconstructedTopK, 20)));
            detail.append(String.format("生产 top20 = %s%n", topN(twoProductionTopK, 20)));
            detail.append(String.format("应推 %d   = %s%n", relevantSet.size(), relevantSet));
        }

        StringBuilder report = new StringBuilder("\n===== T87 recall@k 评测报告 =====\n");
        report.append(String.format("查询数=%d  应推岗位总数=%d  全库在招岗位=%d%n", queries, totalRelevant, allJobs.size()));
        report.append(String.format("召回候选池=%d~%d/%d（丢弃 %d~%d）  C4下限=%d  回退=%s%n",
                poolKeptMin, poolKeptMax, poolTotal, poolTotal - poolKeptMax, poolTotal - poolKeptMin,
                recallFloor, c4Fallback ? "有查询触发（该条退回全量打分）" : "未触发"));
        for (int ki = 0; ki < K_VALUES.length; ki++) {
            int k = K_VALUES[ki];
            report.append(String.format(
                    "k=%-2d 单段 %d/%d  两段 %d/%d  生产两段 %s   （命中查询 单段=%d/%d 两段=%d/%d）%n",
                    k, singleHits[ki], totalRelevant, twoHits[ki], totalRelevant,
                    useFixtures ? "不适用（fixture 不入库）"
                            : String.format("%d/%d", prodHits[ki], totalRelevant),
                    singleBinary[ki], queries, twoBinary[ki], queries));
        }
        report.append("-- 采样池内对照（只在被盲标的岗位里排序，衡量排序质量） --\n");
        for (int ki = 0; ki < K_VALUES.length; ki++) {
            report.append(String.format("k=%-2d 单段 %d/%d  两段 %d/%d%n",
                    K_VALUES[ki], poolSingleHits[ki], totalRelevant, poolTwoHits[ki], totalRelevant));
        }
        report.append("判据 C2（单段top10应推⊆两段top10）: ").append(c2Ok ? "PASS" : "FAIL").append("\n");
        if (!c2Ok) {
            report.append("C2 违规: ").append(String.join("; ", c2Violations)).append("\n");
        }
        report.append(detail);
        log.info(report.toString());

        // 判据 C5：关系图非空（否则重排退化为纯技能名匹配，T87 前提不成立）
        assertTrue(graph.size() > 0, "C5 失败：技能关系图为空（skill_relation 是否未 seed？）");
        // 判据 C2：唯一会让测试变红的硬守卫
        assertTrue(c2Ok, "C2 失败：" + String.join("; ", c2Violations));
    }

    /**
     * 给 Feign 调用挂上"简历归属用户本人"的身份。
     *
     * <p>走的是 {@code FeignAuthPropagationInterceptor} 的既有逻辑（从请求上下文取
     * {@code Authorization} 透传），<b>没有</b>改 job-service 的白名单（它本来就为空），
     * 也没伪造管理员：签的就是 {@code resume.user_id} 对应的那个账号。
     */
    private void attachOwnerAuth(Long resumeId) {
        Long userId;
        try {
            userId = jdbcTemplate.queryForObject("SELECT user_id FROM resume WHERE id = ?", Long.class, resumeId);
        } catch (Exception e) {
            throw new IllegalStateException("取不到 resumeId=" + resumeId + " 的归属用户，无法构造登录态： " + e.getMessage(), e);
        }
        String username = jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
        String role = String.valueOf(jdbcTemplate.queryForObject("SELECT role FROM sys_user WHERE id = ?", Integer.class, userId));

        String token = JwtUtils.generateToken(userId, username, role);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(JwtUtils.HEADER_NAME, JwtUtils.TOKEN_PREFIX + token);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        log.info("T87 评测登录态：userId={} username={} role={}（简历 {} 的归属用户，走正常 Feign 透传）",
                userId, username, role, resumeId);
    }

    private JSONObject loadGroundTruth(String resource) {
        try {
            ClassPathResource res = new ClassPathResource(resource);
            if (!res.exists()) {
                log.warn("{} 不存在，跳过评测", resource);
                return null;
            }
            try (InputStream in = res.getInputStream()) {
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                return JSON.parseObject(text);
            }
        } catch (Exception e) {
            log.warn("读取 ground truth 失败：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 从画像 fixture 直接构造 {@link ResumeProfile}。
     *
     * <p><b>为什么要有这条路</b>：GT 需要"岗位族 × 城市 × 年限 × 学历"的覆盖，但库里只有 2 份真实简历。
     * 造真用户会污染 `resume` 表与演示界面，所以 fixture 只在测试内构造画像 ——
     * 不落库、不进 UI、不冒充任何真人（只有技能/城市/年限/学历四个字段）。
     */
    private ResumeProfile buildFixtureProfile(JSONObject spec) {
        ResumeProfile p = new ResumeProfile();
        p.setExpectedCity(spec.getString("expectedCity"));
        p.setExpectedSalary(spec.getString("expectedSalary"));
        p.setDegree(spec.getString("degree"));
        p.setWorkMonths(spec.getIntValue("workMonths"));
        JSONArray ids = spec.getJSONArray("skillIds");
        JSONArray names = spec.getJSONArray("skillNames");
        StringBuilder text = new StringBuilder();
        if (ids != null) {
            for (int i = 0; i < ids.size(); i++) {
                Long id = ids.getLong(i);
                p.getSkillIds().add(id);
                if (names != null && i < names.size()) {
                    String name = names.getString(i);
                    p.getSkillNames().add(name);
                    p.getSkillNameById().put(id, name);
                    text.append(name).append(' ');
                }
            }
        }
        p.setResumeText(text.toString());
        return p;
    }

    private List<JobDetailDTO> fetchOnSaleJobs() {
        // 2026-10-21 修复：原来只取**第一页 500 条**，而库里有 835 条在招岗位 ⇒
        // job-service 的返回顺序决定了"哪 500 条"被评测，BOSS 只进来 49 条、猎聘占满 451 条，
        // 导致「BOSS 应推 21 条里 20 条根本没进候选池」—— 分母被采样截断，指标不可信。
        // 现在按页拉全量（去重），页数上限只做防御。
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

    private List<Long> scoreTopK(List<JobDetailDTO> jobs, ResumeProfile rp, SkillRelationGraph g,
                                Map<Long, List<JobSkillRef>> skillMap, int topN) {
        List<Scored> list = new ArrayList<>();
        for (JobDetailDTO job : jobs) {
            JobProfile jp = scoringDataLoader.buildJobProfile(job, skillMap);
            MatchScoreResult r = MatchScoringEngine.score(rp, jp, g);
            list.add(new Scored(job.getId(), r.getTotal()));
        }
        list.sort((a, b) -> {
            int cmp = b.score.compareTo(a.score); // 降序（reversed）
            if (cmp != 0) {
                return cmp;
            }
            return Long.compare(a.jobId, b.jobId); // 同分按 jobId 升序，保证可复现
        });
        return list.stream().limit(topN).map(s -> s.jobId).collect(Collectors.toList());
    }

    private List<Long> scoreTwoStageTopK(List<JobDetailDTO> jobs, ResumeProfile rp, SkillRelationGraph g,
                                        Map<Long, List<JobSkillRef>> skillMap, int topN) {
        List<Scored> list = new ArrayList<>();
        for (JobDetailDTO job : jobs) {
            JobProfile jp = scoringDataLoader.buildJobProfile(job, skillMap);
            if (!recallCandidateSelector.isCandidate(rp, jp)) {
                continue;
            }
            MatchScoreResult r = MatchScoringEngine.score(rp, jp, g);
            list.add(new Scored(job.getId(), r.getTotal()));
        }
        list.sort((a, b) -> {
            int cmp = b.score.compareTo(a.score); // 降序（reversed）
            if (cmp != 0) {
                return cmp;
            }
            return Long.compare(a.jobId, b.jobId); // 同分按 jobId 升序，保证可复现
        });
        return list.stream().limit(topN).map(s -> s.jobId).collect(Collectors.toList());
    }

    private List<Long> productionTopK(ResumeDTO rd, int topN) {
        RecommendRequest req = new RecommendRequest();
        req.setResumeId(rd.getId());
        req.setMinScore(BigDecimal.ZERO);
        req.setLimit(topN);
        List<RecommendItem> items = matchService.recommend(req, rd);
        return items.stream().limit(topN).map(RecommendItem::getJobId).collect(Collectors.toList());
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

    /** 打分结果暂存：岗位 id + 总分（BigDecimal，保持与引擎一致的可复现排序）。 */
    private static final class Scored {
        final Long jobId;
        final BigDecimal score;

        Scored(Long jobId, BigDecimal score) {
            this.jobId = jobId;
            this.score = score;
        }
    }
}
