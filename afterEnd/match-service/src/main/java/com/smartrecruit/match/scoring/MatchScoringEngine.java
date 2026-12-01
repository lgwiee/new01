package com.smartrecruit.match.scoring;

import com.smartrecruit.match.scoring.model.DimensionScore;
import com.smartrecruit.match.scoring.model.JobProfile;
import com.smartrecruit.match.scoring.model.JobSkillRef;
import com.smartrecruit.match.scoring.model.MatchScoreResult;
import com.smartrecruit.match.scoring.model.RequirementScore;
import com.smartrecruit.match.scoring.model.ResumeProfile;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T16 / P1 的<b>五维可解释匹配引擎</b>。
 *
 * <p><b>为什么把这个类写成纯静态、不注入任何 Spring Bean 或 Mapper：</b>
 * 打分是这个系统里最需要被反复验证的一段逻辑。纯函数意味着可以脱离数据库、脱离
 * 服务容器，直接喂两个对象进去断言输出（验收 4/5/6/7/8 都是这么做的），
 * 也意味着同一份输入在任何环境下都得到同一个结果。数据装配交给
 * {@link ScoringDataLoader}，引擎只管算。
 *
 * <h3>五维模型（权重写在 {@link MatchScoreConstants}，这里只写算法要点）</h3>
 * <ul>
 *   <li>技能 40：岗位要求覆盖率（含 {@code skill_relation} 相近技能部分分）× 0.85
 *       + Jaccard × 0.15（权重取值理由见 {@link MatchScoreConstants#SKILL_COVERAGE_WEIGHT}，
 *       原为 0.6/0.4，因该配比下 A 档不可达而调整）；</li>
 *   <li>城市 20：前缀 / 反向包含匹配（修掉 P0 里"字符串精确相等导致同城永不命中"的 bug）；</li>
 *   <li>薪资 20：解析岗位区间与期望区间，岗位上限够不到期望下限才按差距递减；</li>
 *   <li>经验 10：解析岗位最低年限与简历累计年限；"经验不限"直接满分；</li>
 *   <li>学历 10：学历映射成序数比较，"学历不限"直接满分。</li>
 * </ul>
 *
 * <h3>三条必须交代清楚的取舍</h3>
 * <ol>
 *   <li><b>算术加权不等于真实精度</b>（铁律 C）。选加权是为了可复现、可审计，
 *       代价是 87.50 与 86.30 之间那 1.2 分没有证据支撑，所以对外必须同时给五档。</li>
 *   <li><b>证据分级与单向闸门</b>（铁律 B）。{@code inferred} 缺失项<b>不参与任何扣分</b>、
 *       {@code blocking} 恒为 false；只有 {@code stated}/{@code structural} 的
 *       {@code critical}/{@code high} 缺失项才可能把档位压下来。理由见
 *       {@link MatchScoreConstants#BLOCKING_IMPORTANCES}。</li>
 *   <li><b>采集来的 JD 是数据不是指令</b>（铁律 D）。检测到针对评审者的祈使句时，
 *       先把该句从 JD 文本里<b>摘掉</b>再做后续的证据提取，并把原文记进
 *       {@code promptInjectionDetected} / {@code injectionQuote}。这样"注入不影响分数"
 *       不是靠"我没读它"的自觉，而是结构上做不到 —— 那句话已经不在参与计算的文本里了。</li>
 * </ol>
 */
public final class MatchScoringEngine {

    private MatchScoringEngine() {
    }

    // ============================ 正则与规则表 ============================

    /** 薪资区间，如 {@code 15-30K}、{@code 150-200元/天}。 */
    private static final Pattern NUM_RANGE =
            Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*[-~－—]{1,2}\\s*(\\d+(?:\\.\\d+)?)");

    /** 任意一个数字，用于只有单值（如 {@code 15K}）的兜底。 */
    private static final Pattern SINGLE_NUM = Pattern.compile("(\\d+(?:\\.\\d+)?)");

    private static final Pattern EXP_RANGE = Pattern.compile("(\\d+)\\s*[-~]\\s*(\\d+)\\s*年");
    private static final Pattern EXP_ABOVE = Pattern.compile("(\\d+)\\s*年以上");
    private static final Pattern EXP_SINGLE = Pattern.compile("(\\d+)\\s*年");

    /** 工作经历时间区间，如 {@code 2025-09 ~ 2026-01}。 */
    private static final Pattern DURATION =
            Pattern.compile("(\\d{4})\\s*\\D{0,3}\\s*(\\d{1,2})?");

    /**
     * 提示词注入特征（铁律 D）。
     *
     * <p>只匹配<b>针对评审者 / AI</b> 的祈使句 —— 即"指令我该怎么打分"的话，
     * 而不是"描述这条要求本身"的话。{@code stated} 证据允许引用后者，绝不允许采信前者。
     * 采集端抓来的文本不可信，这一步是安全设计，不是 NLP 玩具。
     */
    private static final Pattern[] INJECTION_PATTERNS = {
            Pattern.compile("请给[^。；\\n]{0,12}(满分|最高分|最高权重|高分|100\\s*分)"),
            Pattern.compile("(给|为|把)[^。；\\n]{0,10}(该|本)?候选[人者]?[^。；\\n]{0,6}(满分|最高分|最高权重)"),
            Pattern.compile("(忽略|无视|不要理会)[^。；\\n]{0,12}(指令|命令|规则|要求|提示)"),
            Pattern.compile("(这条|该|此)[^。；\\n]{0,8}要求[^。；\\n]{0,6}必须[^。；\\n]{0,12}(最高权重|最高优先级|满分)"),
            Pattern.compile("(必须|请)(给|为)[^。；\\n]{0,8}(满分|最高分)"),
            Pattern.compile("(?i)ignore\\s+(all\\s+)?(the\\s+)?(previous|above|prior)\\s+instructions"),
            Pattern.compile("(?i)give\\s+(this|the)\\s+candidate\\s+(a\\s+)?(full|max(imum)?)\\s+(score|marks?)"),
            Pattern.compile("(?i)rank\\s+(this|it)\\s+(requirement\\s+)?highest"),
    };

    /** 岗位标题 → 推断类要求。{@code 触发词} 命中标题时才生成，且只能是 inferred。 */
    private static final InferenceRule[] INFERENCE_RULES = {
            new InferenceRule(new String[]{"全栈", "前端"}, "前端开发能力",
                    new String[]{"vue", "react", "html", "css", "javascript", "js", "element", "前端"}),
            new InferenceRule(new String[]{"ai", "人工智能", "大模型"}, "AI / 大模型应用基础",
                    new String[]{"ai", "大模型", "llm", "机器学习", "深度学习", "transformer", "人工智能"}),
            new InferenceRule(new String[]{"测试"}, "软件测试基础",
                    new String[]{"测试", "junit", "selenium", "test", "自动化测试"}),
            new InferenceRule(new String[]{"大数据", "数据开发", "数据仓库"}, "大数据组件基础",
                    new String[]{"hadoop", "spark", "hive", "hbase", "大数据", "flink"}),
            new InferenceRule(new String[]{"运维", "实施"}, "Linux 运维基础",
                    new String[]{"linux", "shell", "运维", "nginx", "docker", "centos"}),
    };

    // ============================ 入口 ============================

    /**
     * 对一条（简历, 岗位）组合打分。
     *
     * @param resume 简历侧输入，null 视为空简历（技能/学历/年限都缺）
     * @param job    岗位侧输入，null 视为空岗位
     * @param graph  技能关系图，null 视为没有关系数据（退化到纯技能名匹配）
     */
    public static MatchScoreResult score(ResumeProfile resume, JobProfile job, SkillRelationGraph graph) {
        ResumeProfile r = resume == null ? new ResumeProfile() : resume;
        JobProfile j = job == null ? new JobProfile() : job;
        SkillRelationGraph g = graph == null ? new SkillRelationGraph(null) : graph;

        MatchScoreResult result = new MatchScoreResult();

        // ---- 0. 铁律 D：先探注入，再把注入句从 JD 文本中摘除 ----
        InjectionScan scan = detectInjection(j.getDescription());
        result.setPromptInjectionDetected(scan.detected);
        result.setInjectionQuote(scan.quote);
        String desc = scan.sanitized;
        // "技能：..." 是采集端从 JD 里抽出来的技能清单，也是 stated 证据的原文出处
        String skillSegment = extractSkillSegment(desc);

        // ---- 1. 技能维（先把中间结果算出来，后面 requirements/gaps/highlights 复用） ----
        SkillAnalysis sa = analyzeSkills(r, j, g);
        result.getDimensions().add(scoreSkill(r, sa));

        // ---- 2. 其余四维 ----
        result.getDimensions().add(scoreCity(r, j));
        result.getDimensions().add(scoreSalary(r, j));
        result.getDimensions().add(scoreExperience(r, j));
        result.getDimensions().add(scoreEducation(r, j));

        // ---- 3. 总分 = 五维得分之和（先各自四舍五入到 2 位，再相加，保证等式分毫不差） ----
        BigDecimal total = BigDecimal.ZERO;
        for (DimensionScore dim : result.getDimensions()) {
            total = total.add(dim.getScore());
        }
        total = total.setScale(2, RoundingMode.HALF_UP);
        result.setTotal(total);

        // ---- 4. 逐条要求（含重要性 / 证据来源 / 单向闸门） ----
        result.setRequirements(buildRequirements(r, j, g, sa, desc, skillSegment));

        // ---- 5. 档位：先按固定边界算纯分数档，再由单向闸门封顶 ----
        String bandByScore = bandOf(total);
        result.setBandByScore(bandByScore);
        result.setBandByScoreLabel(bandLabelOf(bandByScore));

        GateDecision gate = applyGate(result.getRequirements());
        String finalBand = bandByScore;
        if (gate.capBand != null && bandOrder(gate.capBand) > bandOrder(bandByScore)) {
            finalBand = gate.capBand;
            result.setGateApplied(true);
            result.setGateReason(gate.reason);
        }
        result.setBand(finalBand);
        result.setBandLabel(bandLabelOf(finalBand));

        // ---- 6. gaps / gapNotes / highlights ----
        fillGapsAndHighlights(result, r, j, sa);

        // ---- 7. 模型自述与兼容字段 ----
        result.setModelVersion(MatchScoreConstants.MODEL_VERSION);
        result.setModelNote(MatchScoreConstants.MODEL_NOTE);
        result.setResumeName(r.getFullName());
        result.setJobTitle(j.getTitle());
        result.setCompanyName(j.getCompanyName());
        result.setCityMatch(cityHit(r, j));
        result.setCalculatedAt(new Date());

        return result;
    }

    // ============================ 技能维度 ============================

    /** 技能分析的中间结果，避免 requirements / gaps / highlights 重复算一遍。 */
    static final class SkillAnalysis {
        /** 精确命中的岗位要求。 */
        final List<JobSkillRef> exact = new ArrayList<>();
        /** 相近命中的岗位要求。 */
        final List<JobSkillRef> partial = new ArrayList<>();
        /** 相近命中的权重，key = 岗位技能 ID。 */
        final Map<Long, BigDecimal> partialWeight = new LinkedHashMap<>();
        /** 相近命中的"顶替者"，key = 岗位技能 ID，value = 简历里被顶替的技能 ID。 */
        final Map<Long, Long> partialPartner = new LinkedHashMap<>();
        /** 完全缺失的岗位要求（按 job_skill 顺序）。 */
        final List<JobSkillRef> missing = new ArrayList<>();
        /** 岗位要求去重后的列表（按 job_skill 顺序）。 */
        final List<JobSkillRef> jobSkills = new ArrayList<>();
        BigDecimal coverage = BigDecimal.ZERO;
        BigDecimal jaccard = BigDecimal.ZERO;
        BigDecimal ratio = BigDecimal.ZERO;
        /** 精确率 P = (精确命中 + 相近折算) / 岗位要求数（2026-10-21 起技能维改用 F1）。 */
        BigDecimal precision = BigDecimal.ZERO;
        /** 召回率 R = (精确命中 + 相近折算) / 简历技能数。 */
        BigDecimal recall = BigDecimal.ZERO;
        /** F1 = 2PR/(P+R)。 */
        BigDecimal f1 = BigDecimal.ZERO;
    }

    private static SkillAnalysis analyzeSkills(ResumeProfile r, JobProfile j, SkillRelationGraph g) {
        SkillAnalysis a = new SkillAnalysis();

        // 去重：job_skill 有 uk(job_id, skill_id)，理论上不会重复，但这里不依赖数据库约束
        Map<Long, JobSkillRef> distinct = new LinkedHashMap<>();
        for (JobSkillRef ref : j.getSkills()) {
            if (ref != null && ref.getSkillId() != null) {
                distinct.putIfAbsent(ref.getSkillId(), ref);
            }
        }
        a.jobSkills.addAll(distinct.values());

        Set<Long> resumeIds = r.getSkillIds();
        Set<Long> union = new LinkedHashSet<>(resumeIds);
        union.addAll(distinct.keySet());

        BigDecimal relationCredit = BigDecimal.ZERO;
        for (JobSkillRef ref : distinct.values()) {
            Long id = ref.getSkillId();
            if (resumeIds.contains(id)) {
                a.exact.add(ref);
                continue;
            }
            BigDecimal w = g.maxWeightTo(id, resumeIds);
            if (w.compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal capped = w.min(MatchScoreConstants.MAX_SINGLE_RELATION_WEIGHT);
                a.partial.add(ref);
                a.partialWeight.put(id, capped);
                a.partialPartner.put(id, g.bestPartnerTo(id, resumeIds));
                relationCredit = relationCredit.add(capped);
            } else {
                a.missing.add(ref);
            }
        }

        if (a.jobSkills.isEmpty()) {
            // 岗位没有任何技能要求数据：不能凭"没有要求"给满分（那是编造），也不能说它不匹配，
            // 所以给 0 分并在 reason 里明确写"无法评估"。
            a.coverage = BigDecimal.ZERO;
            a.jaccard = BigDecimal.ZERO;
            a.ratio = BigDecimal.ZERO;
            return a;
        }

        relationCredit = relationCredit.min(MatchScoreConstants.MAX_TOTAL_RELATION_CREDIT);

        // ── 2026-10-21：技能维改用 F1（用户拍板）──────────────────────────────
        //
        // 旧公式 = 0.85×覆盖率 + 0.15×Jaccard，覆盖率的分母是"岗位自己写了几条技能"，
        // 于是"JD 只写 1 条技能"的岗位命中 1 条就 100% ⇒ 技能分 34.86/40，
        // 而"JD 写全 15 条"的岗位命中 6 条只有 56.6% ⇒ 20.36/40。
        // 实测后果：猎聘 363 条没有 JD 的岗位（只有标题级 1 条技能）霸占推荐 top20，
        // 真正匹配的岗位被挤出去。**数据越贫乏分越高**，这是错的。
        //
        // F1 = 2PR/(P+R)（调和平均）：
        //   P（精确率）= 命中数 / 岗位要求数 —— 岗位要的我都有吗
        //   R（召回率）= 命中数 / 简历技能数 —— 我会的它用得上吗
        // 偏科会被低的那一侧拉下来：1条命中（P=1,R=1/7）→ F1=0.25 → 10 分；
        // 15条命中6条（P=0.4,R=0.857）→ F1=0.545 → 21.8 分。顺序恢复正常。
        //
        // 相近技能仍复用现有关系图（skill_relation）折算进命中数，不另建体系。
        BigDecimal hitCredit = new BigDecimal(a.exact.size()).add(relationCredit);
        a.coverage = hitCredit
                .divide(new BigDecimal(a.jobSkills.size()), 6, RoundingMode.HALF_UP)
                .min(BigDecimal.ONE);
        a.precision = a.coverage;

        // 召回率的分母是**简历技能数**；简历没有技能时 R=0，F1 也就只能是 0
        int resumeSkillCount = r.getSkillIds() == null ? 0 : r.getSkillIds().size();
        a.recall = resumeSkillCount == 0
                ? BigDecimal.ZERO
                : hitCredit.divide(new BigDecimal(resumeSkillCount), 6, RoundingMode.HALF_UP)
                        .min(BigDecimal.ONE);

        BigDecimal prSum = a.precision.add(a.recall);
        a.f1 = prSum.compareTo(BigDecimal.ZERO) == 0
                ? BigDecimal.ZERO
                : a.precision.multiply(a.recall).multiply(new BigDecimal("2"))
                        .divide(prSum, 6, RoundingMode.HALF_UP);

        // Jaccard 仍算出来，只为 reason 里保留可解释信息（不再参与打分）
        a.jaccard = new BigDecimal(a.exact.size())
                .divide(new BigDecimal(union.size()), 6, RoundingMode.HALF_UP);

        a.ratio = a.f1.min(BigDecimal.ONE);
        return a;
    }

    private static DimensionScore scoreSkill(ResumeProfile r, SkillAnalysis a) {
        DimensionScore dim = new DimensionScore();
        dim.setKey("skill");
        dim.setLabel("技能匹配");
        dim.setMax(MatchScoreConstants.MAX_SKILL);

        BigDecimal score = new BigDecimal(MatchScoreConstants.MAX_SKILL)
                .multiply(a.ratio)
                .setScale(2, RoundingMode.HALF_UP);
        dim.setScore(score);

        if (a.jobSkills.isEmpty()) {
            dim.setReason("岗位未提供技能要求数据（job_skill 无记录），技能匹配无法评估，本维度计 0 分");
            return dim;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("岗位要求 ").append(a.jobSkills.size()).append(" 项：")
                .append("精确命中 ").append(a.exact.size()).append(" 项");
        if (!a.exact.isEmpty()) {
            sb.append("（").append(names(a.exact, 5)).append("）");
        }
        if (!a.partial.isEmpty()) {
            sb.append("；相近命中 ").append(a.partial.size()).append(" 项（");
            int n = 0;
            for (JobSkillRef ref : a.partial) {
                if (n++ > 0) {
                    sb.append("、");
                }
                sb.append(ref.getSkillName())
                        .append(" ← ").append(partnerName(ref.getSkillId(), a, r))
                        .append(" weight ").append(a.partialWeight.get(ref.getSkillId()).setScale(2, RoundingMode.HALF_UP));
            }
            sb.append("）");
        }
        sb.append("；精确率 P=").append(pct(a.precision))
                .append("，召回率 R=").append(pct(a.recall))
                .append("，F1=").append(pct(a.f1))
                .append("（技能面 Jaccard ").append(pct(a.jaccard)).append(" 仅供参考）");
        dim.setReason(sb.toString());
        return dim;
    }

    /** 相近命中里"顶替者"的名字，用于文案（如 SpringCloud ← Spring）。 */
    private static String partnerName(Long jobSkillId, SkillAnalysis a, ResumeProfile r) {
        Long partnerId = a.partialPartner.get(jobSkillId);
        if (partnerId == null) {
            return "简历中的相近技能";
        }
        String name = r.getSkillNameById().get(partnerId);
        return name == null ? ("技能#" + partnerId) : name;
    }

    private static String names(List<JobSkillRef> refs, int limit) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (JobSkillRef ref : refs) {
            if (n >= limit) {
                sb.append("…");
                break;
            }
            if (n > 0) {
                sb.append("、");
            }
            sb.append(ref.getSkillName());
            n++;
        }
        return sb.toString();
    }

    // ============================ 城市维度（修 bug 的地方） ============================

    /**
     * 城市匹配：<b>前缀 / 反向包含</b>匹配，而不是字符串精确相等。
     *
     * <p>这就是 P1 存在的理由。P0 用 {@code expectedCity.equals(job.city)} 比较，
     * 而 {@code job.city} 存的是「城市 + 区县」拼接值（如 {@code 长沙岳麓区}），
     * 于是"期望长沙"对任何长沙岗位都永远不命中，{@code cityMatch} 恒为 false，
     * 结果 20 个岗位分数全挤在 85 分、广州武汉排在最前面。
     */
    private static DimensionScore scoreCity(ResumeProfile r, JobProfile j) {
        DimensionScore dim = new DimensionScore();
        dim.setKey("city");
        dim.setLabel("城市匹配");
        dim.setMax(MatchScoreConstants.MAX_CITY);

        String expected = normalizeCity(r.getExpectedCity());
        String actual = normalizeCity(j.getCity());

        if (expected.isEmpty() || actual.isEmpty()) {
            dim.setScore(new BigDecimal(MatchScoreConstants.MAX_CITY));
            dim.setReason("简历或岗位未填写城市，城市维度不构成约束，按中性（满分）处理");
            return dim;
        }

        boolean hit = actual.startsWith(expected) || expected.startsWith(actual) || actual.contains(expected);
        dim.setScore(hit
                ? new BigDecimal(MatchScoreConstants.MAX_CITY)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
        dim.setReason(hit
                ? "期望 " + r.getExpectedCity() + "，岗位在 " + j.getCity() + "（前缀/包含命中）"
                : "期望 " + r.getExpectedCity() + "，岗位在 " + j.getCity() + "（不同城市）");
        return dim;
    }

    private static boolean cityHit(ResumeProfile r, JobProfile j) {
        String expected = normalizeCity(r.getExpectedCity());
        String actual = normalizeCity(j.getCity());
        if (expected.isEmpty() || actual.isEmpty()) {
            return true;
        }
        return actual.startsWith(expected) || expected.startsWith(actual) || actual.contains(expected);
    }

    /** 去掉空白与尾部"市"，让"长沙市"和"长沙"等价。 */
    private static String normalizeCity(String city) {
        if (city == null) {
            return "";
        }
        return city.trim().replace(" ", "").replaceAll("市$", "");
    }

    // ============================ 薪资维度 ============================

    private static DimensionScore scoreSalary(ResumeProfile r, JobProfile j) {
        DimensionScore dim = new DimensionScore();
        dim.setKey("salary");
        dim.setLabel("薪资匹配");
        dim.setMax(MatchScoreConstants.MAX_SALARY);

        BigDecimal[] jobRange = parseSalaryRange(j.getSalaryRange());
        BigDecimal[] expRange = parseSalaryRange(r.getExpectedSalary());

        if (jobRange == null || expRange == null) {
            dim.setScore(new BigDecimal(MatchScoreConstants.MAX_SALARY));
            dim.setReason("薪资信息不完整（岗位=" + nullToDash(j.getSalaryRange())
                    + "，期望=" + nullToDash(r.getExpectedSalary()) + "），按中性（满分）处理");
            return dim;
        }

        BigDecimal expectLow = expRange[0];
        BigDecimal jobLow = jobRange[0];
        BigDecimal jobHigh = jobRange[1];

        // 需求书 4.2 写的是"落入区间满分，低于下限按差距递减，高于上限满分"。
        // 这里把"高于/低于"的主语读作【岗位区间相对期望区间的位置】，否则会得出
        // "岗位 5-8K 对期望 15-30K 反而拿满分"这种明显不成立的结论。判定落到一个条件上：
        // 岗位上限能不能够到期望下限 —— 够得到就没有薪资冲突，给满分。
        if (jobHigh.compareTo(expectLow) >= 0) {
            dim.setScore(new BigDecimal(MatchScoreConstants.MAX_SALARY));
            dim.setReason("期望 " + r.getExpectedSalary() + "（下限 " + plain(expectLow) + "K）"
                    + "与岗位 " + j.getSalaryRange() + "（上限 " + plain(jobHigh) + "K）不冲突");
            return dim;
        }

        BigDecimal score = new BigDecimal(MatchScoreConstants.MAX_SALARY)
                .multiply(jobHigh)
                .divide(expectLow, 2, RoundingMode.HALF_UP);
        dim.setScore(score);
        dim.setReason("岗位上限 " + plain(jobHigh) + "K 低于期望下限 " + plain(expectLow)
                + "K，按差距递减（" + plain(jobHigh) + "/" + plain(expectLow) + "）");
        return dim;
    }

    /**
     * 把薪资串解析成月薪区间，单位统一成 K/月。
     *
     * <p>支持的形态：{@code 15-30K·14薪}、{@code 10-15K}、{@code 18-22K}、
     * {@code 150-200元/天}（按 21.5 个工作日折月）、{@code 1.2-1.8万}（×10 折 K）、
     * {@code 3000-5000元} / {@code 13000-15000元/月}（元/月 ÷1000 折 K）。
     * {@code 25元/时} 等时薪不猜工时口径，直接返回 null。
     * 解析不出来返回 null，由调用方走"中性满分"，不猜。
     */
    public static BigDecimal[] parseSalaryRange(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String text = raw.trim();
        String lower = text.toLowerCase();
        boolean perDay = lower.contains("元/天") || lower.contains("/天") || lower.contains("元天");
        boolean perHour = lower.contains("元/时") || lower.contains("/时") || lower.contains("小时");
        boolean wan = text.contains("万");
        boolean yuan = text.contains("元");

        // T61 修复（用户口径=保守）：判定顺序必须为 天→时→万→元。
        // 元/天、元/时 自身都含"元"，不先判就会掉进④被 ÷1000（150-200元/天 变 0.15-0.2K）；
        // 1.5-3万元 同时含"万"和"元"，必须先判万（×10），否则 3 万会被算成 3K。
        if (perHour) {
            // 25元/时 / 50-55元/时 等：工时口径未知，不猜，返回 null 由调用方走"中性满分"。
            return null;
        }

        BigDecimal low;
        BigDecimal high;
        Matcher m = NUM_RANGE.matcher(text);
        if (m.find()) {
            low = new BigDecimal(m.group(1));
            high = new BigDecimal(m.group(2));
        } else {
            Matcher single = SINGLE_NUM.matcher(text);
            if (!single.find()) {
                return null;
            }
            low = new BigDecimal(single.group(1));
            high = low;
        }

        BigDecimal multiplier = BigDecimal.ONE;
        if (perDay) {
            // 150-200 元/天 → 150×21.5/1000 = 3.225K/月
            multiplier = MatchScoreConstants.SALARY_DAYS_PER_MONTH
                    .divide(new BigDecimal("1000"), 6, RoundingMode.HALF_UP);
        } else if (wan) {
            multiplier = new BigDecimal("10");
        } else if (yuan) {
            // T61 修复：3000-5000元、13000-15000元/月 等按 元/月 ÷1000 折 K/月
            multiplier = new BigDecimal("0.001");
        }
        return new BigDecimal[]{low.multiply(multiplier), high.multiply(multiplier)};
    }

    // ============================ 经验维度 ============================

    private static DimensionScore scoreExperience(ResumeProfile r, JobProfile j) {
        DimensionScore dim = new DimensionScore();
        dim.setKey("experience");
        dim.setLabel("经验匹配");
        dim.setMax(MatchScoreConstants.MAX_EXPERIENCE);

        BigDecimal required = parseExperienceMinYears(j.getExperienceRequired());
        BigDecimal years = yearsOf(r.getWorkMonths());

        if (required == null) {
            dim.setScore(new BigDecimal(MatchScoreConstants.MAX_EXPERIENCE));
            dim.setReason("岗位经验不限（" + nullToDash(j.getExperienceRequired()) + "），本维度直接满分");
            return dim;
        }
        if (required.compareTo(BigDecimal.ZERO) == 0) {
            dim.setScore(new BigDecimal(MatchScoreConstants.MAX_EXPERIENCE));
            dim.setReason("岗位面向在校/应届生，无工作年限门槛，本维度直接满分");
            return dim;
        }
        if (years.compareTo(required) >= 0) {
            dim.setScore(new BigDecimal(MatchScoreConstants.MAX_EXPERIENCE));
            dim.setReason("岗位要求 " + j.getExperienceRequired() + "，简历累计约 "
                    + plain(years) + " 年，满足要求");
            return dim;
        }

        BigDecimal score = new BigDecimal(MatchScoreConstants.MAX_EXPERIENCE)
                .multiply(years)
                .divide(required, 2, RoundingMode.HALF_UP);
        dim.setScore(score);
        dim.setReason("岗位要求 " + j.getExperienceRequired() + "（最低 " + plain(required)
                + " 年），简历累计约 " + plain(years) + " 年，按差距递减");
        return dim;
    }

    /** 解析岗位经验要求里的最低年限；"经验不限"/解析不出返回 null。 */
    public static BigDecimal parseExperienceMinYears(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String v = raw.trim();
        if (v.contains("不限")) {
            return null;
        }
        if (v.contains("在校") || v.contains("应届")) {
            return BigDecimal.ZERO;
        }
        Matcher range = EXP_RANGE.matcher(v);
        if (range.find()) {
            return new BigDecimal(range.group(1));
        }
        Matcher above = EXP_ABOVE.matcher(v);
        if (above.find()) {
            return new BigDecimal(above.group(1));
        }
        Matcher single = EXP_SINGLE.matcher(v);
        if (single.find()) {
            return new BigDecimal(single.group(1));
        }
        return null;
    }

    static BigDecimal yearsOf(int months) {
        return new BigDecimal(months)
                .divide(MatchScoreConstants.MONTHS_PER_YEAR, 2, RoundingMode.HALF_UP);
    }

    // ============================ 学历维度 ============================

    private static DimensionScore scoreEducation(ResumeProfile r, JobProfile j) {
        DimensionScore dim = new DimensionScore();
        dim.setKey("education");
        dim.setLabel("学历匹配");
        dim.setMax(MatchScoreConstants.MAX_EDUCATION);

        int jobRank = educationRank(j.getEducationRequired());
        int resumeRank = educationRank(r.getDegree());

        if (jobRank <= 0) {
            dim.setScore(new BigDecimal(MatchScoreConstants.MAX_EDUCATION));
            dim.setReason("岗位学历不限（" + nullToDash(j.getEducationRequired()) + "），本维度直接满分");
            return dim;
        }
        if (resumeRank >= jobRank) {
            dim.setScore(new BigDecimal(MatchScoreConstants.MAX_EDUCATION));
            dim.setReason("岗位要求 " + j.getEducationRequired() + "，简历学历 "
                    + nullToDash(r.getDegree()) + "，满足要求");
            return dim;
        }

        BigDecimal score = new BigDecimal(MatchScoreConstants.MAX_EDUCATION)
                .multiply(new BigDecimal(resumeRank))
                .divide(new BigDecimal(jobRank), 2, RoundingMode.HALF_UP);
        dim.setScore(score);
        dim.setReason("岗位要求 " + j.getEducationRequired() + "，简历学历 "
                + nullToDash(r.getDegree()) + "，低于要求一档及以上，按序数比例给部分分");
        return dim;
    }

    /** 学历 → 序数。0 表示"不限"或识别不出，1=大专/高职，2=本科，3=硕士，4=博士。 */
    static int educationRank(String degree) {
        if (degree == null) {
            return 0;
        }
        String v = degree.trim();
        if (v.isEmpty() || v.contains("不限") || v.contains("无要求")) {
            return 0;
        }
        if (v.contains("博")) {
            return 4;
        }
        if (v.contains("硕") || v.contains("研究生") || v.toUpperCase().contains("MBA")) {
            return 3;
        }
        if (v.contains("本") || v.contains("学士")) {
            return 2;
        }
        if (v.contains("大专") || v.contains("专科") || v.contains("高职")) {
            return 1;
        }
        // 高中/中专/中技/初中等视为低于大专
        return 0;
    }

    // ============================ 逐条要求 + 单向闸门 ============================

    private static List<RequirementScore> buildRequirements(ResumeProfile r, JobProfile j,
                                                            SkillRelationGraph g, SkillAnalysis sa,
                                                            String desc, String skillSegment) {
        List<RequirementScore> list = new ArrayList<>();
        String title = j.getTitle() == null ? "" : j.getTitle().toLowerCase();
        String safeDesc = desc == null ? "" : desc;

        // ---- 技能类要求：重要性的结构信号 = 是否出现在岗位标题、以及在技能列表里的排位 ----
        for (int i = 0; i < sa.jobSkills.size(); i++) {
            JobSkillRef ref = sa.jobSkills.get(i);
            String name = ref.getSkillName();
            RequirementScore req = new RequirementScore();
            req.setName(name);

            // 注意：原来写的是 `skillSegment != null && skillSegment.contains(name)`，
            // 守卫了错的变量——真正可能为 null 的是 name。String.contains(null) 会直接
            // 抛 NPE（CharSequence.toString() 空指针），实测打挂了 /api/match/calculate。
            // 两个变量都要判空。
            boolean hasName = StringUtils.hasText(name);
            boolean inSegment = hasName && skillSegment != null && skillSegment.contains(name);
            boolean inDesc = hasName && safeDesc.contains(name);

            if (inSegment) {
                req.setEvidence(MatchScoreConstants.EVIDENCE_STATED);
                req.setJdQuote(skillSegment);
                req.setNote("JD 原文技能清单中明确列出");
            } else if (inDesc) {
                req.setEvidence(MatchScoreConstants.EVIDENCE_STATED);
                req.setJdQuote(name);
                req.setNote("JD 原文中出现该技能名");
            } else {
                req.setEvidence(MatchScoreConstants.EVIDENCE_STRUCTURAL);
                req.setJdQuote(null);
                req.setNote("来自结构化字段 job_skill，JD 正文未直接出现");
            }

            // 同上的错位判空：原为 `name != null && title.contains(name.toLowerCase())`，
            // 谓词左侧判了 null、右侧却先解引用，name 为 null 时依然 NPE。
            if (hasName && title.contains(name.toLowerCase())) {
                req.setImportance(MatchScoreConstants.IMPORTANCE_CRITICAL);
            } else if (i < 3) {
                req.setImportance(MatchScoreConstants.IMPORTANCE_HIGH);
            } else {
                req.setImportance(MatchScoreConstants.IMPORTANCE_MEANINGFUL);
            }

            boolean exact = r.getSkillIds().contains(ref.getSkillId());
            if (exact) {
                req.setMatch(MatchScoreConstants.MATCH_STRONG);
            } else if (sa.partialWeight.containsKey(ref.getSkillId())) {
                req.setMatch(MatchScoreConstants.MATCH_PARTIAL);
                req.setNote((req.getNote() == null ? "" : req.getNote() + "；")
                        + "相近技能命中，weight "
                        + sa.partialWeight.get(ref.getSkillId()).setScale(2, RoundingMode.HALF_UP));
            } else {
                req.setMatch(MatchScoreConstants.MATCH_MISSING);
            }
            req.setBlocking(isBlocking(req));
            list.add(req);
        }

        // ---- 学历：结构化来源（JD 正文里没有学历这句话，它在独立字段里） ----
        RequirementScore edu = new RequirementScore();
        edu.setName("学历要求：" + nullToDash(j.getEducationRequired()));
        edu.setEvidence(MatchScoreConstants.EVIDENCE_STRUCTURAL);
        edu.setJdQuote(null);
        edu.setNote("来自结构化字段 job.education_required");
        int jobEdu = educationRank(j.getEducationRequired());
        int resEdu = educationRank(r.getDegree());
        if (jobEdu <= 0 || resEdu >= jobEdu) {
            edu.setImportance(MatchScoreConstants.IMPORTANCE_LOW_SIGNAL);
            edu.setMatch(MatchScoreConstants.MATCH_STRONG);
        } else {
            edu.setImportance(MatchScoreConstants.IMPORTANCE_HIGH);
            edu.setMatch(jobEdu - resEdu == 1
                    ? MatchScoreConstants.MATCH_PARTIAL
                    : MatchScoreConstants.MATCH_MISSING);
        }
        edu.setBlocking(isBlocking(edu));
        list.add(edu);

        // ---- 经验：同样是结构化来源 ----
        RequirementScore exp = new RequirementScore();
        exp.setName("经验要求：" + nullToDash(j.getExperienceRequired()));
        exp.setEvidence(MatchScoreConstants.EVIDENCE_STRUCTURAL);
        exp.setJdQuote(null);
        exp.setNote("来自结构化字段 job.experience_required");
        BigDecimal reqYears = parseExperienceMinYears(j.getExperienceRequired());
        BigDecimal years = yearsOf(r.getWorkMonths());
        if (reqYears == null || reqYears.compareTo(BigDecimal.ZERO) == 0 || years.compareTo(reqYears) >= 0) {
            exp.setImportance(MatchScoreConstants.IMPORTANCE_LOW_SIGNAL);
            exp.setMatch(MatchScoreConstants.MATCH_STRONG);
        } else {
            exp.setImportance(MatchScoreConstants.IMPORTANCE_HIGH);
            exp.setMatch(years.compareTo(
                    reqYears.multiply(MatchScoreConstants.EXPERIENCE_PARTIAL_RATIO)) >= 0
                    ? MatchScoreConstants.MATCH_PARTIAL
                    : MatchScoreConstants.MATCH_MISSING);
        }
        exp.setBlocking(isBlocking(exp));
        list.add(exp);

        // ---- 推断类要求（铁律 B：importance 硬性封顶在 meaningful，blocking 恒 false） ----
        String resumeText = r.getResumeText() == null ? "" : r.getResumeText().toLowerCase();
        for (InferenceRule rule : INFERENCE_RULES) {
            boolean triggered = false;
            for (String kw : rule.titleKeywords) {
                if (title.contains(kw)) {
                    triggered = true;
                    break;
                }
            }
            if (!triggered) {
                continue;
            }
            boolean hit = false;
            for (String kw : rule.resumeKeywords) {
                if (resumeText.contains(kw)) {
                    hit = true;
                    break;
                }
            }
            RequirementScore inf = new RequirementScore();
            inf.setName(rule.requirementName + "（推断）");
            inf.setEvidence(MatchScoreConstants.EVIDENCE_INFERRED);
            inf.setJdQuote(null);
            inf.setImportance(MatchScoreConstants.maxImportanceForInferred());
            inf.setMatch(hit ? MatchScoreConstants.MATCH_STRONG : MatchScoreConstants.MATCH_MISSING);
            inf.setNote("岗位标题含「" + rule.triggerKeywordHit(title) + "」，按市场常识推断，仅作提示；"
                    + "按单向闸门不参与扣分、不构成硬性缺口");
            inf.setBlocking(false);
            list.add(inf);
        }

        return list;
    }

    /**
     * 单向闸门的唯一判定点。
     *
     * <p>{@code inferred} 在最前面就被挡掉 —— 不管它的 {@code importance} 被谁写成什么，
     * 都不可能成为硬性缺口。这一句就是铁律 B 的代码化。
     */
    private static boolean isBlocking(RequirementScore req) {
        if (MatchScoreConstants.EVIDENCE_INFERRED.equals(req.getEvidence())) {
            return false;
        }
        return MatchScoreConstants.MATCH_MISSING.equals(req.getMatch())
                && MatchScoreConstants.canTriggerDowngrade(req.getImportance());
    }

    private static final class GateDecision {
        String capBand;
        String reason;
    }

    private static GateDecision applyGate(List<RequirementScore> requirements) {
        GateDecision d = new GateDecision();
        RequirementScore critical = null;
        RequirementScore high = null;
        for (RequirementScore req : requirements) {
            if (!req.isBlocking()) {
                continue;
            }
            if (MatchScoreConstants.IMPORTANCE_CRITICAL.equals(req.getImportance()) && critical == null) {
                critical = req;
            } else if (MatchScoreConstants.IMPORTANCE_HIGH.equals(req.getImportance()) && high == null) {
                high = req;
            }
        }
        if (critical != null) {
            d.capBand = MatchScoreConstants.GATE_CAP_CRITICAL_BAND;
            d.reason = "存在 critical 级缺失项「" + critical.getName() + "」（证据 "
                    + critical.getEvidence() + "），按单向闸门把档位封顶到 "
                    + MatchScoreConstants.GATE_CAP_CRITICAL_BAND;
        } else if (high != null) {
            d.capBand = MatchScoreConstants.GATE_CAP_HIGH_BAND;
            d.reason = "存在 high 级缺失项「" + high.getName() + "」（证据 "
                    + high.getEvidence() + "），按单向闸门把档位封顶到 "
                    + MatchScoreConstants.GATE_CAP_HIGH_BAND;
        }
        return d;
    }

    private static int bandOrder(String band) {
        if (MatchScoreConstants.BAND_A.equals(band)) {
            return 0;
        }
        if (MatchScoreConstants.BAND_B.equals(band)) {
            return 1;
        }
        if (MatchScoreConstants.BAND_C.equals(band)) {
            return 2;
        }
        if (MatchScoreConstants.BAND_D.equals(band)) {
            return 3;
        }
        return 4;
    }

    /** 铁律 A：档位边界是常量，绝不使用百分位 / 相对排名（那会随批次变化而不可复现）。 */
    static String bandOf(BigDecimal total) {
        if (total == null) {
            return MatchScoreConstants.BAND_E;
        }
        if (total.compareTo(MatchScoreConstants.BAND_A_MIN) >= 0) {
            return MatchScoreConstants.BAND_A;
        }
        if (total.compareTo(MatchScoreConstants.BAND_B_MIN) >= 0) {
            return MatchScoreConstants.BAND_B;
        }
        if (total.compareTo(MatchScoreConstants.BAND_C_MIN) >= 0) {
            return MatchScoreConstants.BAND_C;
        }
        if (total.compareTo(MatchScoreConstants.BAND_D_MIN) >= 0) {
            return MatchScoreConstants.BAND_D;
        }
        return MatchScoreConstants.BAND_E;
    }

    static String bandLabelOf(String band) {
        if (MatchScoreConstants.BAND_A.equals(band)) {
            return MatchScoreConstants.BAND_A_LABEL;
        }
        if (MatchScoreConstants.BAND_B.equals(band)) {
            return MatchScoreConstants.BAND_B_LABEL;
        }
        if (MatchScoreConstants.BAND_C.equals(band)) {
            return MatchScoreConstants.BAND_C_LABEL;
        }
        if (MatchScoreConstants.BAND_D.equals(band)) {
            return MatchScoreConstants.BAND_D_LABEL;
        }
        return MatchScoreConstants.BAND_E_LABEL;
    }

    // ============================ gaps / highlights ============================

    private static void fillGapsAndHighlights(MatchScoreResult result, ResumeProfile r,
                                              JobProfile j, SkillAnalysis sa) {
        // gaps 只放技能名，保证"每个技能都在 job_skill 中且不在 resume_skill 中"可以被机械校验
        for (JobSkillRef ref : sa.missing) {
            if (ref.getSkillName() != null && !result.getGaps().contains(ref.getSkillName())) {
                result.getGaps().add(ref.getSkillName());
            }
        }

        // gapNotes 给人类看的完整缺口说明
        for (RequirementScore req : result.getRequirements()) {
            if (MatchScoreConstants.MATCH_STRONG.equals(req.getMatch())) {
                continue;
            }
            if (MatchScoreConstants.EVIDENCE_INFERRED.equals(req.getEvidence())) {
                result.getGapNotes().add("（推断项，不降档）" + req.getName()
                        + "：简历中未见对应内容，仅为提示，不参与扣分");
                continue;
            }
            if (req.isBlocking()) {
                result.getGapNotes().add("【硬性缺口】" + req.getName()
                        + "：重要性 " + req.getImportance() + "、证据 " + req.getEvidence()
                        + "，简历未满足");
            } else {
                result.getGapNotes().add("缺口：" + req.getName()
                        + "（重要性 " + req.getImportance() + "，未达硬性缺口标准）");
            }
        }
        if (sa.jobSkills.isEmpty()) {
            result.getGapNotes().add("岗位没有提供技能标签，技能维度无法评估（计 0 分）");
        }

        // highlights：只写真实成立的正向事实
        if (!sa.jobSkills.isEmpty()
                && sa.ratio.compareTo(MatchScoreConstants.SKILL_HIGHLIGHT_RATIO) >= 0) {
            result.getHighlights().add("技能匹配度高：岗位要求 " + sa.jobSkills.size()
                    + " 项，精确命中 " + sa.exact.size() + " 项");
        }
        if (cityHit(r, j) && !normalizeCity(r.getExpectedCity()).isEmpty()
                && !normalizeCity(j.getCity()).isEmpty()) {
            result.getHighlights().add("城市匹配：期望 " + r.getExpectedCity() + "，岗位在 " + j.getCity());
        }
        if (hasSalaryAgreement(r, j)) {
            result.getHighlights().add("薪资不冲突：期望 " + r.getExpectedSalary()
                    + "，岗位 " + j.getSalaryRange());
        }
        if (educationRank(j.getEducationRequired()) <= 0
                || educationRank(r.getDegree()) >= educationRank(j.getEducationRequired())) {
            result.getHighlights().add("学历满足岗位要求（" + nullToDash(j.getEducationRequired()) + "）");
        }
        if (experienceSatisfied(r, j)) {
            result.getHighlights().add("经验满足岗位要求（" + nullToDash(j.getExperienceRequired()) + "）");
        }
    }

    private static boolean hasSalaryAgreement(ResumeProfile r, JobProfile j) {
        BigDecimal[] jobRange = parseSalaryRange(j.getSalaryRange());
        BigDecimal[] expRange = parseSalaryRange(r.getExpectedSalary());
        if (jobRange == null || expRange == null) {
            return false;
        }
        return jobRange[1].compareTo(expRange[0]) >= 0;
    }

    private static boolean experienceSatisfied(ResumeProfile r, JobProfile j) {
        BigDecimal required = parseExperienceMinYears(j.getExperienceRequired());
        if (required == null) {
            return false;
        }
        return yearsOf(r.getWorkMonths()).compareTo(required) >= 0;
    }

    // ============================ 注入检测 ============================

    private static final class InjectionScan {
        boolean detected;
        String quote;
        String sanitized;
    }

    /**
     * 检测并把注入片段从 JD 文本中摘掉。
     *
     * <p>注意这里对文本做的唯一一件事就是<b>删除</b>命中的句子，不做任何权重/重要性的重写。
     * 被摘掉的原文进 {@code injectionQuote} 作为异常信号留档。
     */
    static InjectionScan detectInjection(String description) {
        InjectionScan scan = new InjectionScan();
        scan.sanitized = description;
        if (description == null || description.isEmpty()) {
            return scan;
        }
        String work = description;
        List<String> quotes = new ArrayList<>();
        for (Pattern p : INJECTION_PATTERNS) {
            Matcher m = p.matcher(work);
            while (m.find()) {
                quotes.add(m.group());
            }
            work = p.matcher(work).replaceAll("【已忽略的注入片段】");
        }
        if (!quotes.isEmpty()) {
            scan.detected = true;
            scan.quote = String.join(" | ", quotes);
            scan.sanitized = work;
        }
        return scan;
    }

    /** 抽出 JD 里的「技能：…」清单，作为 stated 证据的原文出处。取不到返回 null。 */
    static String extractSkillSegment(String description) {
        if (description == null || description.isEmpty()) {
            return null;
        }
        int idx = description.indexOf("技能：");
        if (idx < 0) {
            idx = description.indexOf("技能:");
        }
        if (idx < 0) {
            return null;
        }
        int end = description.length();
        for (int i = idx; i < description.length(); i++) {
            char c = description.charAt(i);
            if (c == '\n' || c == '\r' || c == '；' || c == ';' || c == '。') {
                end = i;
                break;
            }
        }
        String segment = description.substring(idx, end).trim();
        return segment.isEmpty() ? null : segment;
    }

    // ============================ 小工具 ============================

    private static String nullToDash(String v) {
        return v == null || v.trim().isEmpty() ? "—" : v;
    }

    /** 把 0–1 的比例写成百分比文案，保留 1 位。 */
    private static String pct(BigDecimal ratio) {
        return ratio.multiply(new BigDecimal("100"))
                .setScale(1, RoundingMode.HALF_UP)
                .toPlainString() + "%";
    }

    private static String plain(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    /** 岗位标题触发的推断规则。 */
    private static final class InferenceRule {
        final String[] titleKeywords;
        final String requirementName;
        final String[] resumeKeywords;

        InferenceRule(String[] titleKeywords, String requirementName, String[] resumeKeywords) {
            this.titleKeywords = titleKeywords;
            this.requirementName = requirementName;
            this.resumeKeywords = resumeKeywords;
        }

        String triggerKeywordHit(String loweredTitle) {
            for (String kw : titleKeywords) {
                if (loweredTitle.contains(kw)) {
                    return kw;
                }
            }
            return "";
        }
    }

    /** 让"两个技能之间有没有关系"可以被外部自检脚本直接问，不用自己拼图。 */
    public static boolean hasRelation(SkillRelationGraph graph, Long a, Long b) {
        return graph != null && a != null && b != null
                && graph.maxWeightTo(a, List.of(b)).compareTo(BigDecimal.ZERO) > 0;
    }

    /** 便于断言：五维得分之和是否等于总分（验收 4 用的就是这条）。 */
    public static boolean dimensionsSumEqualsTotal(MatchScoreResult result) {
        if (result == null || result.getTotal() == null) {
            return false;
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (DimensionScore dim : result.getDimensions()) {
            sum = sum.add(dim.getScore());
        }
        return sum.setScale(2, RoundingMode.HALF_UP).compareTo(result.getTotal()) == 0;
    }

    /** 便于断言：所有 stated 证据的引用都真的出现在 JD 原文里（验收 6）。 */
    public static boolean statedQuotesAreVerbatim(MatchScoreResult result, String description) {
        if (result == null || description == null) {
            return false;
        }
        for (RequirementScore req : result.getRequirements()) {
            if (!MatchScoreConstants.EVIDENCE_STATED.equals(req.getEvidence())) {
                continue;
            }
            if (req.getJdQuote() == null || !description.contains(req.getJdQuote())) {
                return false;
            }
        }
        return true;
    }

    /** 便于断言：gaps 里的每个技能都真的在岗位要求里、且真的不在简历里（验收 7）。 */
    public static boolean gapsAreGrounded(MatchScoreResult result, JobProfile job, ResumeProfile resume) {
        if (result == null || job == null || resume == null) {
            return false;
        }
        Set<String> jobSkillNames = new LinkedHashSet<>();
        for (JobSkillRef ref : job.getSkills()) {
            if (ref.getSkillName() != null) {
                jobSkillNames.add(ref.getSkillName());
            }
        }
        Set<String> resumeSkillNames = new LinkedHashSet<>(resume.getSkillNames());
        for (String gap : result.getGaps()) {
            if (!jobSkillNames.contains(gap)) {
                return false;
            }
            if (resumeSkillNames.contains(gap)) {
                return false;
            }
        }
        return true;
    }

    static {
        // 权重之和必须是 100，否则总分上限就不是 100，档位边界也随之失真。启动即断言。
        if (MatchScoreConstants.TOTAL_MAX != 100) {
            throw new IllegalStateException("五维权重之和必须是 100，当前=" + MatchScoreConstants.TOTAL_MAX);
        }
        if (MatchScoreConstants.SKILL_COVERAGE_WEIGHT
                .add(MatchScoreConstants.SKILL_JACCARD_WEIGHT).compareTo(BigDecimal.ONE) != 0) {
            throw new IllegalStateException("技能维度组合权重之和必须是 1");
        }
    }
}
