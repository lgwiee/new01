package com.smartrecruit.job.credibility;

/**
 * T19 / P2「岗位可信度分级」的全部常量。
 *
 * <p><b>为什么单独建常量类：</b>需求书 §3.1 明确要求"档位边界写死在常量类里，
 * 不许散落魔法值"，写法与 T16 的 {@code MatchScoreConstants} 保持一致 ——
 * 答辩被问"为什么 L4 是 40 分"时能直接指到这个文件。
 *
 * <p><b>先说清楚这个分数不是什么（最重要）：</b>
 * <ul>
 *   <li>它<b>不是真假判决</b>。L5 不代表"这是假招聘"，只代表"可复核的负面信号比较多"。</li>
 *   <li>它<b>不参与匹配总分</b>。匹配分是"岗位 vs 简历"，可信度是"岗位 vs 真实性"，
 *       两者混算会把"你很适合这个岗"和"这个岗信息不全"揉成一个数，两边都说不清。</li>
 *   <li>它是<b>规则累加</b>，不是模型打分。同一条岗位任何时候算都是同一个结果
 *       （需求书 §3.4 第 4 条要求连调 3 次完全一致）。</li>
 * </ul>
 */
public final class CredibilityConstants {

    private CredibilityConstants() {
    }

    // ======================= 基础分与档位边界 =======================

    /**
     * 起始分 100，命中一条信号就加减对应分值。
     *
     * <p>为什么是"从满分往下扣"而不是"从 0 往上加"：正向信号（COMPLETE_PROFILE /
     * VERIFIED_SOURCE）在我们的数据里几乎所有岗位都有，用加分制会让绝大多数岗位
     * 拿到接近满分的虚高分数；扣分制下"没被扣分"才是真正的信息。
     */
    public static final int BASE_SCORE = 100;

    /** 分数下限。多条高风险叠加时不许出现负分（负分没有任何解释力）。 */
    public static final int MIN_SCORE = 0;

    /** 分数上限。正向信号叠加也不许超过 100。 */
    public static final int MAX_SCORE = 100;

    /**
     * L1 下限 90 —— 信息完整，可信。
     *
     * <p><b>T23/P2 由 85 上调到 90</b>。原因：85 的门槛下，命中一条中风险（-10）
     * 还稳稳落在 L1，导致 L1 占了全库 82.7%（206/249），"信息完整"这个标签
     * 因此失去了区分力 —— 一个几乎无门槛的档位，等于没有档位。
     * 90 意味着"最多只能丢 10 分"，也就是最多容忍一条中风险。
     */
    public static final int L1_MIN = 90;
    /** L2 下限 70 —— 基本可信 */
    public static final int L2_MIN = 70;
    /** L3 下限 55 —— 需留意 */
    public static final int L3_MIN = 55;
    /** L4 下限 40 —— 信号可疑。低于 40 即 L5（0–39）。 */
    public static final int L4_MIN = 40;

    public static final String L1 = "L1";
    public static final String L2 = "L2";
    public static final String L3 = "L3";
    public static final String L4 = "L4";
    public static final String L5 = "L5";

    public static final String L1_LABEL = "信息完整，可信";
    public static final String L2_LABEL = "基本可信";
    public static final String L3_LABEL = "需留意";
    public static final String L4_LABEL = "信号可疑";
    public static final String L5_LABEL = "高度可疑";

    /** 对外（filter-options）暴露的等级全集，前端按这个顺序渲染筛选标签。 */
    public static final java.util.List<String> FILTER_LEVELS = java.util.List.of(L1, L2, L3, L4, L5);

    // ======================= 扣分档位 =======================

    /**
     * 高风险信号扣分。<b>T23/P2 由 -15 加大到 -20</b>。
     *
     * <p>为什么加大：原来 -15 时，单条高风险把分数压到 85，而 L1 门槛当时正好是 85 ——
     * 也就是说"命中一条高风险"和"完全干净"拿的是同一个等级。这在答辩上很难自圆其说：
     * 老师会问"既然你说有高风险信号，为什么它还是最可信那一档？"
     */
    public static final int PENALTY_HIGH = -20;

    /**
     * 中风险信号扣分。<b>T23/P2 由 -8 加大到 -10</b>，与高风险保持 2:1 的比例关系，
     * 便于口头解释：两条中风险相当于一条高风险。
     */
    public static final int PENALTY_MEDIUM = -10;
    /** 低风险信号扣分 */
    public static final int PENALTY_LOW = -3;
    /** 正向信号加分 */
    public static final int BONUS_POSITIVE = 5;

    /**
     * INDUSTRY_NULL 单独一档，扣 5 分而不是中风险通用的 8 分。
     *
     * <p>需求书 §3.2 的脚注要求"INDUSTRY_NULL 的扣分必须 ≤ 5 分，且单独命中时不得把
     * 等级压到 L4/L5"，理由是：<b>行业字段为空是我们自己采集覆盖不足造成的
     * （T17 有意不编造，等滴灌自然覆盖），不是招聘方的问题</b>。
     * 把自家的数据缺口当成岗位的可疑信号，是在冤枉对方。
     *
     * <p>这里刻意<b>偏离</b>中风险 -10 的统一档位（T23/P2 后），就是为了让它轻到不足以单独改变结论。
     */
    public static final int PENALTY_INDUSTRY_NULL = -5;

    // ======================= 硬闸门（T23/P2 新增） =======================

    /**
     * 是否启用"命中任意一条高风险信号即封顶"的硬闸门。恒为 true，留成常量是为了
     * 答辩现场能一句话关掉做对照演示，也为了让这段逻辑在代码里可检索。
     */
    public static final boolean HARD_GATE_ENABLED = true;

    /**
     * 硬闸门的封顶等级：命中 ≥1 条 HIGH 风险时，等级<b>不得高于 L3</b>。
     *
     * <p><b>为什么需要这道闸门，光靠扣分不够吗？</b>
     * 不够。扣分是"加减法"，正向信号会把分数加回去 —— 一条岗位完全可以既命中
     * ANON_COMPANY（-20）又拿到 COMPLETE_PROFILE（+5）和 VERIFIED_SOURCE（+5），
     * 净分 90，按纯加分逻辑又落回 L1。也就是说<b>"有高风险信号"这个事实
     * 被正向信号抵消掉了</b>，而这恰恰是我们最不想被抵消的信息。
     *
     * <p>闸门与扣分是两件事：扣分决定<b>同档位内的排序</b>（credibilityScore 仍在用），
     * 闸门决定<b>最高能到哪一档</b>。两者叠加后，"命中高风险"这个事实无论如何
     * 都不会被抹掉。
     *
     * <p>为什么封顶在 L3 而不是 L4：L4 的文案是"信号可疑"，属于对招聘方的负面评价；
     * 而单条高风险信号（比如公司名匿名化）在很多平台是<b>正常展示形态</b>，
     * 直接判"可疑"过重。L3"需留意"是提示用户自己看信号清单，措辞与证据强度匹配。
     */
    public static final String HARD_GATE_MAX_LEVEL = L3;

    /** 闸门触发原因，会随结果一起返回，前端/报告里能看出这一档是被压下来的。 */
    public static final String HARD_GATE_REASON = "命中高风险信号，等级封顶为 L3";

    // ======================= 风险等级 =======================

    public static final String RISK_HIGH = "HIGH";
    public static final String RISK_MEDIUM = "MEDIUM";
    public static final String RISK_LOW = "LOW";
    /** 正向项。它不是"风险"，只是复用同一个信号结构来展示"这条信息是齐的"。 */
    public static final String RISK_POSITIVE = "POSITIVE";

    // ======================= 证据类型 =======================

    /**
     * 原文引用型：{@code matchedText} 是描述/标题/公司名里逐字可找到的片段。
     */
    public static final String EVIDENCE_QUOTE = "QUOTE";

    /**
     * 缺失事实型：{@code matchedText} 描述的是"某项内容不存在"及其<b>取证方式</b>
     * （如 {@code job_skill 中 job_id=246 的技能记录数=0}）。
     *
     * <p>为什么要单列一类：需求书 §3.3 的不对称原则要求"任何一条规则若无法给出
     * matchedText 原文引用，该规则不得参与扣分"。而"没有技能标签""行业为空"这类
     * 信号本来就不可能有命中片段 —— 它们的证据是<b>一个可复核的缺失事实</b>
     * （去库里数一下就能验），不是"命中了什么"。
     *
     * <p>处理方式：这类信号的 matchedText 一律写明<b>在哪儿、数到几个</b>，
     * 让任何人都能独立复核；同时打上 ABSENCE 标记，前端与报告里都能区分
     * "这条是原文命中"还是"这条是信息缺失"。<b>绝不把缺失当成作假的证据。</b>
     */
    public static final String EVIDENCE_ABSENCE = "ABSENCE";

    /**
     * 外部核验型（T29 新增）：{@code matchedText} 是<b>工商登记数据里的逐字片段</b>，
     * 不是岗位文本里的片段。
     *
     * <p>为什么必须和 {@link #EVIDENCE_QUOTE} 分开：QUOTE 的取证路径是"去岗位
     * 描述里搜这段字"，而 T29 的证据在<b>另一个数据源</b>（工商登记）。
     * 混成一类会让复核的人拿着经营范围去岗位描述里搜，搜不到就以为证据是编的。
     * 打上 EXTERNAL 标记，复核路径明确指向
     * {@code company_verify_cache} 表与官方公示系统。
     *
     * <p>这类证据的可信度层级与 QUOTE 不同：它来自外部权威数据源，
     * 但同时也意味着<b>证据强度受限于第三方数据的准确性</b>。
     */
    public static final String EVIDENCE_EXTERNAL = "EXTERNAL";


    // ======================= 各信号的判定阈值 =======================

    /** 描述去掉空白后低于这个字数算"描述过短" */
    public static final int SHORT_DESC_MIN_LENGTH = 40;

    /** 描述去掉空白后达到这个字数，才计入"资料完整"正向项 */
    public static final int COMPLETE_DESC_MIN_LENGTH = 100;

    /** 同公司同名岗位达到这个条数算"批量挂岗" */
    public static final int DUP_POSTS_THRESHOLD = 3;

    /** 规模 ≤ 20-99人 时，薪资下限达到这个数（K）视为不匹配 */
    public static final int SALARY_MIN_K_FOR_SMALL_COMPANY = 30;

    /** 规模 = 0-20人 时，薪资上限达到这个数（K）视为不匹配 */
    public static final int SALARY_MAX_K_FOR_MICRO_COMPANY = 25;

    /** 标题含"无经验/应届"字样时，薪资下限达到这个数（K）视为不合理 */
    public static final int SALARY_MIN_K_FOR_ENTRY = 15;

    /** 薪资上限 / 下限 达到这个倍数视为区间异常 */
    public static final double SALARY_SPAN_RATIO = 3.0;

    /** 描述里出现"要求 N 年以上经验"且 N ≥ 此值，与标题"经验不限"冲突 */
    public static final int EXPERIENCE_CONFLICT_YEARS = 3;

    // ======================= 关键词清单 =======================

    /** 广告/引流话术关键词（高风险） */
    public static final java.util.List<String> ADS_KEYWORDS = java.util.List.of(
            "上二休一", "千元餐补", "高薪", "包吃住", "日结", "周结"
    );

    /** 标题里表示"无经验要求"的关键词 */
    public static final java.util.List<String> ENTRY_KEYWORDS = java.util.List.of(
            "无经验", "接受无经验", "应届", "经验不限"
    );

    // ======================= T29：工商主体核验信号 =======================

    /** 已核验：锚定到主体且登记状态正常（存续/在业）。 */
    public static final String SIG_COMPANY_VERIFIED = "COMPANY_VERIFIED";
    /** 查无此企业：锚定返回 0 条。<b>与"无法核验"严格区分</b>。 */
    public static final String SIG_COMPANY_NOT_FOUND = "COMPANY_NOT_FOUND";
    /** 登记状态异常：注销 / 吊销 / 清算。 */
    public static final String SIG_COMPANY_STATUS_ABNORMAL = "COMPANY_STATUS_ABNORMAL";
    /** 岗位公司名与工商全名差异过大。 */
    public static final String SIG_COMPANY_NAME_MISMATCH = "COMPANY_NAME_MISMATCH";
    /** 经营范围「许可项目」含职业中介活动 / 劳务派遣服务。 */
    public static final String SIG_STAFFING_LICENSE = "STAFFING_LICENSE";
    /** 工商参保规模与岗位声称规模跨两档以上不符。 */
    public static final String SIG_STAFF_SIZE_MISMATCH = "STAFF_SIZE_MISMATCH";
    /** 无法核验：无凭证 / 超时 / 限流 / 匿名名。<b>恒为 0 分，绝不扣分。</b> */
    public static final String SIG_VERIFY_UNAVAILABLE = "VERIFY_UNAVAILABLE";

    /**
     * 工商核验信号的扣分。<b>直接复用既有档位</b>（HIGH=-20 / MEDIUM=-10 / POSITIVE=+5），
     * 不另立一套数 —— 否则同一个"高风险"在不同信号里含义不同，
     * 用户没法横向比较两条岗位。
     *
     * <p>唯一特殊的是 {@link #SIG_VERIFY_UNAVAILABLE}，它恒为 0：
     * "我们没查成"不是"这家公司有问题"，扣分等于把我们的故障记在对方头上。
     */

    /**
     * 规模跨几档算"不符"。
     *
     * <p>为什么是 2 档而不是 1 档：规模数据有时间差 —— 工商参保人数是年报口径
     * （可能滞后一年），岗位上的规模是招聘方自己填的。差一档（
     * 如实际 100-499人、岗位写 500-999人）在正常波动范围内，
     * 不足以说明什么问题；跨两档以上才值得提出来看。
     */
    public static final int STAFF_SIZE_MISMATCH_LEVELS = 2;
}
