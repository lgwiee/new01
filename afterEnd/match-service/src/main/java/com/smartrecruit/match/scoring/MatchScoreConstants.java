package com.smartrecruit.match.scoring;

import java.math.BigDecimal;

/**
 * T16 / P1「可解释多维匹配」的全部可调常量。
 *
 * <p><b>为什么单独建一个常量类：</b>需求书铁律 A 要求"档位边界写死在常量类里"、
 * 第 4.2 节要求"权重作为常量类里的具名常量，不许散落魔法值"。把它们集中在这里，
 * 答辩时被问"你的权重为什么是 40/20/20/10/10"可以直接指到这个文件。
 *
 * <p><b>铁律 C —— 关于这个分数能代表什么，必须自己讲清楚：</b>
 * 本项目<b>故意选择算术加权</b>而不是像参考实现（career-ops）那样做整体判断，
 * 因为毕设需要<b>可复现、可审计</b>：同一份简历 + 同一个岗位，跑多少次都必须得到
 * 同一个数（见验收 1）。代价是：<b>加权总分不代表真实精度</b>。87.50 与 86.30 之间
 * 那 1.2 分的差距没有任何证据支撑，"可复现"不等于"可区分"。所以对外同时给五档
 * （A/B/C/D/E），用档位来兜底，让用户看到的是"推荐/一般/谨慎"而不是一个假的精确数。
 * 这段是答辩时要主动讲的设计取舍，不要等人问。
 */
public final class MatchScoreConstants {

    private MatchScoreConstants() {
    }

    // ======================= 五维权重 =======================

    /**
     * 技能匹配满分 40。
     *
     * <p>理由：技能是招聘筛选里最硬、且本项目唯一有<b>结构化数据</b>支撑的维度 ——
     * {@code resume_skill}（11 行）与 {@code job_skill}（235 行）都是真实的关联表，
     * 不是从文本里猜的。可信度最高的维度给最高权重。
     */
    public static final int MAX_SKILL = 40;

    /**
     * 城市匹配满分 20。
     *
     * <p>理由：地域是"能不能去上班"的现实约束，在求职决策里接近一票否决；
     * 且本项目 {@code job.city} 字段 43 行全部有值、{@code resume.expected_city} 也有值，
     * 数据完整度足以承担 20 分的权重。
     */
    public static final int MAX_CITY = 20;

    /**
     * 薪资匹配满分 20。
     *
     * <p>理由：薪资是求职者第二关心项，且 {@code job.salary_range} 与
     * {@code resume.expected_salary} 都能解析出区间做量化比对。
     */
    public static final int MAX_SALARY = 20;

    /** 经验匹配满分 10。理由：{@code experience_required} 多为"经验不限/1-3年/3-5年"这类粗粒度值，精度撑不起更高权重。 */
    public static final int MAX_EXPERIENCE = 10;

    /** 学历匹配满分 10。理由：学历只有 4-5 个有序档位，是典型的粗粒度硬门槛，给 10 分做门槛惩罚足够。 */
    public static final int MAX_EDUCATION = 10;

    /** 五维满分之和。必须等于 100：验收 4 会断言"五维之和 = 总分"，总分上限也由此锁定。 */
    public static final int TOTAL_MAX = MAX_SKILL + MAX_CITY + MAX_SALARY + MAX_EXPERIENCE + MAX_EDUCATION;

    // ======================= 五档边界（铁律 A：写死，禁用百分位/相对排名） =======================

    /**
     * A 档下限 85 —— 强烈推荐。
     *
     * <p>为什么不能用"百分位/相对排名"：相对排名会随同批次的岗位组成变化而变，
     * 今天 85 分是 A，明天库里多 20 个高薪岗位同样 85 分就掉到 B —— 同样的输入给出
     * 不同的结论，直接违反验收 1 的可复现要求。所以边界必须是绝对常量。
     */
    public static final BigDecimal BAND_A_MIN = new BigDecimal("85");

    /** B 档下限 70 —— 推荐。 */
    public static final BigDecimal BAND_B_MIN = new BigDecimal("70");

    /** C 档下限 55 —— 一般。 */
    public static final BigDecimal BAND_C_MIN = new BigDecimal("55");

    /** D 档下限 40 —— 谨慎。低于 40 即 E 档（0-39）不推荐。 */
    public static final BigDecimal BAND_D_MIN = new BigDecimal("40");

    public static final String BAND_A = "A";
    public static final String BAND_B = "B";
    public static final String BAND_C = "C";
    public static final String BAND_D = "D";
    public static final String BAND_E = "E";

    public static final String BAND_A_LABEL = "强烈推荐";
    public static final String BAND_B_LABEL = "推荐";
    public static final String BAND_C_LABEL = "一般";
    public static final String BAND_D_LABEL = "谨慎";
    public static final String BAND_E_LABEL = "不推荐";

    // ======================= 重要性五档（铁律 B） =======================

    /** 明确必须有：写在岗位标题里、或 JD 原文标为硬性要求。 */
    public static final String IMPORTANCE_CRITICAL = "critical";
    /** 核心要求：位于 JD 技能列表前部，大概率会在面试中被考察。 */
    public static final String IMPORTANCE_HIGH = "high";
    /** 真实要求，但不是决定性因素。 */
    public static final String IMPORTANCE_MEANINGFUL = "meaningful";
    /** 加分项 / 优先项。 */
    public static final String IMPORTANCE_PREFERRED = "preferred";
    /** 泛化描述或低信息量字段（如"经验不限""学历不限"）。 */
    public static final String IMPORTANCE_LOW_SIGNAL = "low_signal";

    // ======================= 证据来源三档（铁律 B） =======================

    /** JD 原文写明 —— 必须附 JD 原文引用（verbatim），不许转述。 */
    public static final String EVIDENCE_STATED = "stated";
    /** JD 没明说，但结构给了权重（标题 / 列表排位 / 落到哪个结构化字段）。 */
    public static final String EVIDENCE_STRUCTURAL = "structural";
    /** 都不是，是用市场常识推断的。 */
    public static final String EVIDENCE_INFERRED = "inferred";

    // ======================= 逐条匹配度 =======================

    public static final String MATCH_STRONG = "strong";
    public static final String MATCH_PARTIAL = "partial";
    public static final String MATCH_MISSING = "missing";

    // ======================= 单向闸门（铁律 B：本文件里最要紧的一段） =======================

    /**
     * 只有这两种重要性能触发"硬性缺口（blocking）"。
     *
     * <p><b>闸门为什么是单向的：</b>把用户<b>缺的</b>要求重要性高估，等于告诉他"别投了"，
     * 这个错误让人<b>错过本该投的机会</b>；把真要求低估，只是面试准备差一点，
     * <b>是可恢复的</b>。所以闸门压在"错了不要紧"的那一侧：
     * <ul>
     *   <li>{@code inferred} 永远不能是 {@code critical} / {@code high}
     *       （见 {@link #maxImportanceForInferred()} 的硬性封顶）；</li>
     *   <li>{@code inferred} 缺失项<b>永远不能单独把岗位判死</b>——
     *       它既不产生 blocking，也<b>不参与任何维度的扣分</b>（见
     *       {@link MatchScoringEngine} 里"inferred 不参与打分"的说明）。</li>
     * </ul>
     * 这一条不是我们拍的，是参考实现 career-ops（modes/oferta.md 的 Importance bands /
     * The gate 两节）里的原话逻辑。
     */
    public static final String[] BLOCKING_IMPORTANCES = {IMPORTANCE_CRITICAL, IMPORTANCE_HIGH};

    /** {@code inferred} 允许的最高重要性。硬性封顶，不允许调用方传入更高值。 */
    public static String maxImportanceForInferred() {
        return IMPORTANCE_MEANINGFUL;
    }

    /** 判断某个重要性是否具备触发"降档/硬性缺口"的资格。 */
    public static boolean canTriggerDowngrade(String importance) {
        if (importance == null) {
            return false;
        }
        for (String allowed : BLOCKING_IMPORTANCES) {
            if (allowed.equals(importance)) {
                return true;
            }
        }
        return false;
    }

    // ======================= 技能关系图 =======================

    /**
     * 关系类型（与 {@code skill_relation.relation_type} 同值）。
     *
     * <p><b>这三种类型是真的参与打分的</b>，不只是注释意义上的分类 ——
     * 见下面的 {@code RELATION_TYPE_COEFFICIENT_*}。
     */
    public static final int RELATION_TYPE_SYNONYM = 1;

    /** 2 = 包含/父子：child 建立在 parent 之上或属于 parent 的技术栈 / 行业域。 */
    public static final int RELATION_TYPE_PARENT_CHILD = 2;

    /** 3 = 相关：可迁移的能力 / 工具 / 业务关联。 */
    public static final int RELATION_TYPE_RELATED = 3;

    /**
     * 关系类型对"相近技能部分分"的折扣系数。
     *
     * <h3>为什么需要它（本次修正的核心）</h3>
     * 修正前 {@code SkillRelationGraph} 只把 {@code skill_relation.weight} 交给打分，
     * <b>relation_type 完全不参与计算</b>（只存在库里和注释里）。那样"同义 / 父子 / 相关"
     * 在打分上完全等价，与"按关系类型差异化给分"的表述不一致。
     *
     * <h3>为什么用"系数"而不是"按类型给固定分"</h3>
     * 现有 60 条关系的 weight 已按类型分层（同义 0.65–0.90、父子 0.70–0.90、相关 0.40–0.80），
     * 是逐条按依据定的、更细的信号。若改成按类型给固定分，会丢掉同一类型内部的强弱差别。
     * 所以做成<b>小幅折扣</b>：weight 仍是主信号，类型只做结构性强弱的微调。
     *
     * <h3>取值理由</h3>
     * <ul>
     *   <li><b>同义 1.00</b>：等价能力，不打折。</li>
     *   <li><b>父子 0.92</b>：同一技术栈的上下位，能力可迁移但不等价。</li>
     *   <li><b>相关 0.82</b>：只是可迁移，最弱一档，明确低于前两者。</li>
     * </ul>
     */
    public static final BigDecimal RELATION_TYPE_COEFFICIENT_SYNONYM = new BigDecimal("1.00");

    public static final BigDecimal RELATION_TYPE_COEFFICIENT_PARENT_CHILD = new BigDecimal("0.92");

    public static final BigDecimal RELATION_TYPE_COEFFICIENT_RELATED = new BigDecimal("0.82");

    /** 未知 / 缺失关系类型时的兜底系数：按最弱档，避免"没类型"反而拿满分。 */
    public static final BigDecimal RELATION_TYPE_COEFFICIENT_UNKNOWN = RELATION_TYPE_COEFFICIENT_RELATED;

    /** 按关系类型取折扣系数。未知 / null → 最弱档（不猜成同义）。 */
    public static BigDecimal relationTypeCoefficient(Integer relationType) {
        if (relationType == null) {
            return RELATION_TYPE_COEFFICIENT_UNKNOWN;
        }
        if (relationType == RELATION_TYPE_SYNONYM) {
            return RELATION_TYPE_COEFFICIENT_SYNONYM;
        }
        if (relationType == RELATION_TYPE_PARENT_CHILD) {
            return RELATION_TYPE_COEFFICIENT_PARENT_CHILD;
        }
        return RELATION_TYPE_COEFFICIENT_RELATED;
    }

    /** 相近技能最多只能顶到"1 个岗位要求"的分量，避免一堆弱相关关系叠加出虚假高分。 */
    public static final BigDecimal MAX_SINGLE_RELATION_WEIGHT = BigDecimal.ONE;

    /**
     * 相近技能的<b>累计</b>部分分上限，单位是"条岗位要求"。
     *
     * <p>3.00 的含义：不管岗位列出多少条要求、简历能通过关系图够到多少条，
     * 相近部分合计最多顶 3 条。没有这个上限时，一个列了十几条技能的大杂烩岗位
     * （如 id=30 列了 19 条）能靠一堆 0.4–0.5 的弱相关关系把技能分堆到一个不真实的水平 ——
     * 那正是"用关系图造分"而不是"用关系图解释分"。
     */
    public static final BigDecimal MAX_TOTAL_RELATION_CREDIT = new BigDecimal("3.00");

    /**
     * 技能维度的组合权重：覆盖率占 0.85，Jaccard 占 0.15。
     *
     * <p><b>这里是对需求书 4.2 字面表述的一处有意修正，必须在上报里点名。</b>
     * 需求书写的是"交集/并集（Jaccard）"。实测下来纯 Jaccard 会把"简历技能多"当成惩罚：
     * 简历有 11 个技能，只要求 Java/MySQL/Spring 三个技能的纯 Java 岗位（库里的 id=31）
     * Jaccard 只有 3/11=0.273 → 技能分 10.9；而列了 19 条技能的大杂烩岗位（id=30）
     * Jaccard 反而 8/22=0.364 → 技能分 14.6。<b>越对口的岗位分越低</b>，与推荐目标相反。
     * 所以以"岗位要求覆盖率"为主指标（招聘语义下真正关心的是"岗位要的东西你会不会"），
     * 保留 Jaccard 作为"技能面相似度"副指标，两者加权，且两个数都写进 reason，仍然完全可复现。
     *
     * <p><b>为什么从 0.6/0.4 再调到 0.85/0.15（本次调整的实测依据）。</b>
     * 0.6/0.4 的方向是对的，但 0.4 的 Jaccard 权重留下了一个致命副作用：
     * 覆盖率达到 100% 的岗位，技能维也只能拿到
     * 40 × (0.6 + 0.4 × 0.273) = 28.36 分，五维满分 100 的模型因此被压到 83.36 封顶。
     * 实测全库 264 个在招岗位：<b>最高分 83.36（id=80），A 档（≥85）一条都没有</b>，
     * 分布是 B=10 / C=30 / D=52 / E=172 —— 五档模型实际退化成四档，
     * 需求书要求的"强烈推荐"这一档在系统里永远不会出现，这是设计缺陷而不是数据问题。
     *
     * <p><b>降到 0.15 而不是归零的理由。</b>Jaccard 衡量的是两个技能面的"宽度差异"，
     * 而这个差异只在简历技能面<b>窄于</b>岗位要求时才是负面信号 —— 那种情况已经由
     * 覆盖率完整表达了（没覆盖到就是 coverage 掉下来）。反过来，求职者会得比岗位要求多
     * 不构成劣势，不该扣分。所以 Jaccard 的信息量与覆盖率高度重叠，作为主权衡因子是重复计分，
     * 保留 0.15 只用于区分"覆盖率相同的两个岗位，技能面贴合度更高的那个略占优"，
     * 属于同类排序时的微调，不参与档位划分。
     *
     * <p>调整后 id=80 的技能维 = 40 × (0.85 + 0.15 × 0.273) = 35.64，总分 90.64，A 档可达。
     */
    public static final BigDecimal SKILL_COVERAGE_WEIGHT = new BigDecimal("0.85");

    /** Jaccard 在技能维度里的组合权重。与 {@link #SKILL_COVERAGE_WEIGHT} 相加为 1。 */
    public static final BigDecimal SKILL_JACCARD_WEIGHT = new BigDecimal("0.15");

    // ======================= 单向闸门对档位的封顶 =======================

    /**
     * 存在 {@code critical} 缺失项（且证据为 stated/structural）时，档位封顶到 C。
     *
     * <p>这是铁律 B 里"降档"的落点：{@code total} 仍然等于五维之和（验收 4 的等式不能破），
     * 但<b>对外档位</b>会被压下来，并在输出里给出 {@code bandByScore}（纯分数档）、
     * {@code gateApplied}、{@code gateReason} 三个字段，让这次压制完全可审计、可复现 ——
     * 用的是固定常量而不是"相对排名"式的临场判断。
     */
    public static final String GATE_CAP_CRITICAL_BAND = BAND_C;

    /** 只有 {@code high} 级缺失项时，档位封顶到 B。 */
    public static final String GATE_CAP_HIGH_BAND = BAND_B;


    // ======================= 解析用 =======================

    /** "150-200元/天"换算成月薪用的月工作日数（21.75 天的简化取整）。 */
    public static final BigDecimal SALARY_DAYS_PER_MONTH = new BigDecimal("21.5");

    /** 每年月数，用于把工作月数换算成年限。 */
    public static final BigDecimal MONTHS_PER_YEAR = new BigDecimal("12");

    /** 经验匹配里"达到要求一半即给部分分"的比例。 */
    public static final BigDecimal EXPERIENCE_PARTIAL_RATIO = new BigDecimal("0.5");

    /** 技能覆盖率（精确命中 + 相近命中）/ 岗位要求数，达到该值即可写进 highlights。 */
    public static final BigDecimal SKILL_HIGHLIGHT_RATIO = new BigDecimal("0.6");

    // ======================= 输出口径 =======================

    /** 打分模型版本号。改变任何权重或算法口径时必须递增，便于区分历史 score_detail 的来源。 */
    public static final String MODEL_VERSION = "T16-P1-five-dim-v1";

    /**
     * 写在每次输出里的模型自述。铁律 C 要求把"这个分能代表什么"讲出来，
     * 与其只写在注释里，不如让接口响应也带上，前端可以原样展示给用户。
     */
    public static final String MODEL_NOTE =
            "本分数为算术加权结果（技能40/城市20/薪资20/经验10/学历10），用于排序与追溯，不代表真实精度；"
                    + "档位（A/B/C/D/E）按固定边界由总分推出。请以档位与逐条要求说明为准，不要把小数点后的差异当作结论。";
}
