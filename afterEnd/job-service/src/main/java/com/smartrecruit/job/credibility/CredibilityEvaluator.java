package com.smartrecruit.job.credibility;

import com.smartrecruit.job.company.CompanyVerification;
import com.smartrecruit.job.company.CompanyVerifyConstants;
import com.smartrecruit.job.employer.EmployerTypeConstants;
import com.smartrecruit.job.employer.EmployerTypeResult;
import com.smartrecruit.job.util.JobDescriptionParser;
import com.smartrecruit.job.util.TextEvidence;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T19 / P2 岗位可信度评估器：把一条岗位评成 L1–L5，并给出命中的全部信号。
 *
 * <p><b>三条必须守住的原则（违反任何一条这个分数就没有意义）：</b>
 * <ol>
 *   <li><b>不判真假。</b>L5 的含义是"负面信号较多"，不是"这是假招聘"。
 *       我们没有工商数据、没有举报数据、没有 AI 核验（平台 Key 不可用），
 *       手上只有采集下来的文本 —— 用文本去判真假是越权。</li>
 *   <li><b>不对称。</b>只允许"信息不足"降档，不允许把"没证据"当成"有假"。
 *       所有缺失类信号都必须标明 {@code ABSENCE} 并给出取证方式。</li>
 *   <li><b>可复现。</b>纯规则、无随机、无时间依赖、无外部调用。同一条岗位
 *       任何时候评估都是同一个结果（需求书 §3.4 要求连调 3 次完全一致）。</li>
 * </ol>
 *
 * <p><b>任何输入都不抛异常</b>：字段为 null 时对应信号跳过（等于"没命中"），
 * 绝不能因为一条岗位数据残缺就让整页 500。
 */
public final class CredibilityEvaluator {

    private CredibilityEvaluator() {
    }

    // ==================== 正则 ====================

    /** 薪资区间：40-70K、10-13K、5-10K（允许小数与空格） */
    private static final Pattern SALARY_RANGE = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*[-~至]\\s*(\\d+(?:\\.\\d+)?)\\s*[kK]");

    /** 薪资单值：20K */
    private static final Pattern SALARY_SINGLE = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*[kK]");

    /** 描述里出现"N 年以上经验" */
    private static final Pattern DESC_EXPERIENCE_YEARS = Pattern.compile("(\\d+)\\s*年以上");

    /** 标题里的年限要求：3-5年、3年以上 */
    private static final Pattern TITLE_EXPERIENCE_YEARS = Pattern.compile("(\\d+)\\s*年以上|经验\\s*(\\d+)\\s*年|(\\d+)\\s*-\\s*(\\d+)\\s*年");

    /** 手机号 */
    private static final Pattern PHONE = Pattern.compile("1[3-9]\\d{9}");

    /** 微信号：关键字后接 5-20 位字母数字下划线横线 */
    private static final Pattern WECHAT = Pattern.compile("(?:微信|weixin|WeChat|wx)\\s*[:：]?\\s*([-_a-zA-Z0-9]{5,20})");

    /** QQ 号 */
    private static final Pattern QQ = Pattern.compile("(?:QQ|qq|Qq|扣扣)\\s*[:：]?\\s*(\\d{5,12})");

    // ==================== 主入口 ====================

    /**
     * 评估一条岗位。
     *
     * @param job          岗位行，允许字段为 null
     * @param employerType P1 算出的招聘方身份（HEADHUNTER 会触发高风险信号）
     * @param parsed       已解析的描述；传 null 时内部会自行解析一次
     * @param ctx          批量预取数据；传 null 时按"查不到"处理
     * @return 评估结果，永不为 null
     */
    public static CredibilityResult evaluate(com.smartrecruit.job.entity.Job job,
                                             EmployerTypeResult employerType,
                                             JobDescriptionParser.ParsedDescription parsed,
                                             CredibilityContext ctx) {
        return evaluate(job, employerType, parsed, ctx, null);
    }

    /**
     * T29 重载：额外带上工商主体核验结论。
     *
     * <p><b>为什么用重载而不是改原方法签名：</b>原签名被列表页、详情页、
     * 全库统计三处调用，它们都<b>不该</b>触发外部核验，也不该因为这次改动
     * 产生任何结果差异。保留原签名并让它用 {@code null} 委托，
     * 就等于用编译器保证了"未核验时行为逐字节不变" ——
     * 这比靠人工检查每个调用点更可靠。
     *
     * @param verification 工商核验结论。{@code null} 或状态为
     *                     {@code UNCHECKED} 时，<b>不产生任何新信号</b>，
     *                     结果与不传此参数完全一致。
     */
    public static CredibilityResult evaluate(com.smartrecruit.job.entity.Job job,
                                             EmployerTypeResult employerType,
                                             JobDescriptionParser.ParsedDescription parsed,
                                             CredibilityContext ctx,
                                             CompanyVerification verification) {
        CredibilityResult result = new CredibilityResult();
        List<CredibilitySignal> signals = new ArrayList<>();

        if (job == null) {
            result.setLevel(CredibilityConstants.L5);
            result.setLevelLabel(CredibilityConstants.L5_LABEL);
            result.setScore(CredibilityConstants.MIN_SCORE);
            return result;
        }

        JobDescriptionParser.ParsedDescription desc =
                parsed != null ? parsed : JobDescriptionParser.parse(job.getDescription());
        CredibilityContext context = ctx != null ? ctx : CredibilityContext.empty();

        String title = job.getTitle();
        String companyName = job.getCompanyName();
        String description = job.getDescription();
        String salaryRange = job.getSalaryRange();
        String employerTypeValue = employerType == null ? EmployerTypeConstants.UNKNOWN : employerType.getType();

        // ---------- 高风险 ----------
        detectAnonCompany(signals, companyName);
        detectHeadhunterPost(signals, employerTypeValue);
        detectSalaryScaleMismatch(signals, salaryRange, scaleOf(job, desc), scaleTextOf(job, desc));
        detectUnrealisticEntry(signals, title, salaryRange);
        detectAdsKeywords(signals, description);
        detectExperienceConflict(signals, title, description);

        // ---------- 中风险 ----------
        detectShortDesc(signals, description);
        detectNoSkillTags(signals, job.getId(), context);
        detectRecruiterTitleMissing(signals, desc);
        detectContactInDesc(signals, description, job.getId());
        detectIndustryNull(signals, job.getIndustry());

        // ---------- 低风险 / 正向 ----------
        detectNoFinancingInfo(signals, desc);
        detectDupPosts(signals, companyName, title, context);
        detectCompleteProfile(signals, job, desc, context);
        detectVerifiedSource(signals, job.getSourceUrl(), context);

        // ---------- T29：工商核验（可选，未核验时零信号） ----------
        detectCompanyVerification(signals, companyName, job.getCompanyScale(), verification);

        int score = CredibilityConstants.BASE_SCORE;
        for (CredibilitySignal signal : signals) {
            score += signal.getDelta();
        }
        score = Math.max(CredibilityConstants.MIN_SCORE, Math.min(CredibilityConstants.MAX_SCORE, score));

        // INDUSTRY_NULL 兜底：只命中它一条时，不许把岗位压到 L4/L5。
        // 理由写在 CredibilityConstants.PENALTY_INDUSTRY_NULL —— 行业为空是我们采集没覆盖到，
        // 拿自己的数据缺口去扣岗位的分，等于冤枉对方。
        if (isOnlyIndustryNullNegative(signals)) {
            score = Math.max(score, CredibilityConstants.L3_MIN);
        }

        result.setScore(score);
        result.setLevel(levelOf(score));
        result.setLevelLabel(labelOf(score));
        result.setSignals(signals);

        // 硬闸门（T23/P2）：命中任意一条高风险信号 → 等级不得高于 L3。
        // 放在扣分之后单独执行，是因为它管的是"最高能到哪一档"，与分值无关：
        // 正向信号（COMPLETE_PROFILE / VERIFIED_SOURCE）能把分数加回 90 分落回 L1，
        // 但"这条岗位有高风险信号"是个事实，不该被加分抵消掉。
        // 详细说明见 CredibilityConstants.HARD_GATE_MAX_LEVEL。
        if (CredibilityConstants.HARD_GATE_ENABLED && hasHighRiskSignal(signals)
                && betterThan(levelOf(score), CredibilityConstants.HARD_GATE_MAX_LEVEL)) {
            result.setLevel(CredibilityConstants.HARD_GATE_MAX_LEVEL);
            result.setLevelLabel(labelOfLevel(CredibilityConstants.HARD_GATE_MAX_LEVEL));
            result.setHardGateApplied(true);
            result.setHardGateReason(CredibilityConstants.HARD_GATE_REASON);
        }
        return result;
    }

    // ==================== 高风险信号 ====================

    private static void detectAnonCompany(List<CredibilitySignal> signals, String companyName) {
        if (companyName == null) {
            return;
        }
        Matcher matcher = EmployerTypeConstants.ANON_COMPANY_PATTERN.matcher(companyName);
        if (matcher.find()) {
            signals.add(new CredibilitySignal(
                    "ANON_COMPANY", "匿名化公司名", CredibilityConstants.RISK_HIGH,
                    CredibilityConstants.PENALTY_HIGH, CredibilityConstants.EVIDENCE_QUOTE,
                    companyName,
                    "BOSS 对部分岗位（多为代招）隐藏真实公司名。这不等于公司有问题，但意味着你无法在投递前核实雇主。"));
        }
    }

    private static void detectHeadhunterPost(List<CredibilitySignal> signals, String employerTypeValue) {
        if (EmployerTypeConstants.HEADHUNTER.equals(employerTypeValue)) {
            signals.add(new CredibilitySignal(
                    "HEADHUNTER_POST", "猎头代招", CredibilityConstants.RISK_HIGH,
                    CredibilityConstants.PENALTY_HIGH, CredibilityConstants.EVIDENCE_QUOTE,
                    "招聘方身份识别结果 = 猎头代招",
                    "猎头是合法业态，但岗位信息经二手转述，薪资与要求的描述可能与实际用工方不一致。"));
        }
    }

    private static void detectSalaryScaleMismatch(List<CredibilitySignal> signals,
                                                  String salaryRange, int rank, String scaleText) {
        if (salaryRange == null || rank <= 0) {
            return;
        }
        double[] salary = parseSalaryK(salaryRange);
        if (salary == null) {
            return;
        }
        double min = salary[0];
        double max = salary[1];

        // 规模 ≤ 20-99人（rank 1 或 2）且薪资下限 ≥ 30K
        if (rank <= 2 && min >= CredibilityConstants.SALARY_MIN_K_FOR_SMALL_COMPANY) {
            signals.add(new CredibilitySignal(
                    "SALARY_SCALE_MISMATCH", "规模与薪资不匹配", CredibilityConstants.RISK_HIGH,
                    CredibilityConstants.PENALTY_HIGH, CredibilityConstants.EVIDENCE_QUOTE,
                    "规模：" + scaleText + "；薪资：" + salaryRange,
                    "百人以内公司开出 " + (int) min + "K 以上底薪，与同规模公司的常见水平偏离较大，建议先核实薪资结构。"));
            return;
        }
        // 规模 = 0-20人 且薪资上限 ≥ 25K
        if (rank == 1 && max >= CredibilityConstants.SALARY_MAX_K_FOR_MICRO_COMPANY) {
            signals.add(new CredibilitySignal(
                    "SALARY_SCALE_MISMATCH", "规模与薪资不匹配", CredibilityConstants.RISK_HIGH,
                    CredibilityConstants.PENALTY_HIGH, CredibilityConstants.EVIDENCE_QUOTE,
                    "规模：" + scaleText + "；薪资：" + salaryRange,
                    "20 人以内公司薪资上限达 " + (int) max + "K，与规模不匹配。"));
        }
    }

    private static void detectUnrealisticEntry(List<CredibilitySignal> signals, String title, String salaryRange) {
        if (title == null || salaryRange == null) {
            return;
        }
        double[] salary = parseSalaryK(salaryRange);
        if (salary == null) {
            return;
        }
        double min = salary[0];
        double max = salary[1];

        String entryWord = TextEvidence.findFirstKeyword(title, CredibilityConstants.ENTRY_KEYWORDS);
        if (entryWord != null && min >= CredibilityConstants.SALARY_MIN_K_FOR_ENTRY) {
            signals.add(new CredibilitySignal(
                    "UNREALISTIC_ENTRY", "无经验高薪", CredibilityConstants.RISK_HIGH,
                    CredibilityConstants.PENALTY_HIGH, CredibilityConstants.EVIDENCE_QUOTE,
                    TextEvidence.excerpt(title, entryWord, TextEvidence.DEFAULT_RADIUS) + "；薪资：" + salaryRange,
                    "标题声明无经验要求，但薪资下限 " + (int) min + "K 明显高于同门槛岗位，需警惕以高薪吸引投递。"));
            return;
        }
        // 区间跨度 ≥ 3 倍：5-20K 这种"下限很低上限很高"是典型的引流写法
        if (min > 0 && max / min >= CredibilityConstants.SALARY_SPAN_RATIO) {
            signals.add(new CredibilitySignal(
                    "UNREALISTIC_ENTRY", "薪资区间异常", CredibilityConstants.RISK_HIGH,
                    CredibilityConstants.PENALTY_HIGH, CredibilityConstants.EVIDENCE_QUOTE,
                    "薪资：" + salaryRange,
                    "薪资上限是下限的 " + String.format("%.1f", max / min) + " 倍，区间过宽通常意味着实际薪资接近下限。"));
        }
    }

    private static void detectAdsKeywords(List<CredibilitySignal> signals, String description) {
        if (description == null) {
            return;
        }
        String hit = TextEvidence.findFirstKeyword(description, CredibilityConstants.ADS_KEYWORDS);
        if (hit != null) {
            signals.add(new CredibilitySignal(
                    "ADS_KEYWORDS", "广告引流话术", CredibilityConstants.RISK_HIGH,
                    CredibilityConstants.PENALTY_HIGH, CredibilityConstants.EVIDENCE_QUOTE,
                    TextEvidence.excerpt(description, hit, TextEvidence.DEFAULT_RADIUS),
                    "描述含「" + hit + "」等常见于批量招人的引流话术，岗位职责信息通常偏少。"));
        }
    }

    private static void detectExperienceConflict(List<CredibilitySignal> signals, String title, String description) {
        if (title == null || description == null) {
            return;
        }
        boolean titleNoExp = title.contains("经验不限");
        boolean descNoExp = description.contains("经验不限");

        Matcher descYears = DESC_EXPERIENCE_YEARS.matcher(description);
        if (titleNoExp && descYears.find()) {
            int years = Integer.parseInt(descYears.group(1));
            if (years >= CredibilityConstants.EXPERIENCE_CONFLICT_YEARS) {
                signals.add(new CredibilitySignal(
                        "EXPERIENCE_CONFLICT", "经验要求自相矛盾", CredibilityConstants.RISK_HIGH,
                        CredibilityConstants.PENALTY_HIGH, CredibilityConstants.EVIDENCE_QUOTE,
                        TextEvidence.excerptAt(description, descYears, TextEvidence.DEFAULT_RADIUS),
                        "标题写「经验不限」，描述却要求 " + years + " 年以上经验，两处口径不一致。"));
                return;
            }
        }

        if (descNoExp) {
            Matcher titleYears = TITLE_EXPERIENCE_YEARS.matcher(title);
            if (titleYears.find()) {
                int years = firstNonEmptyGroup(titleYears);
                if (years >= CredibilityConstants.EXPERIENCE_CONFLICT_YEARS) {
                    signals.add(new CredibilitySignal(
                            "EXPERIENCE_CONFLICT", "经验要求自相矛盾", CredibilityConstants.RISK_HIGH,
                            CredibilityConstants.PENALTY_HIGH, CredibilityConstants.EVIDENCE_QUOTE,
                            TextEvidence.excerptAt(title, titleYears, TextEvidence.DEFAULT_RADIUS),
                            "描述写「经验不限」，标题却要求 " + years + " 年以上经验，两处口径不一致。"));
                }
            }
        }
    }

    // ==================== 中风险信号 ====================

    private static void detectShortDesc(List<CredibilitySignal> signals, String description) {
        int length = TextEvidence.lengthWithoutWhitespace(description);
        if (length < CredibilityConstants.SHORT_DESC_MIN_LENGTH) {
            signals.add(new CredibilitySignal(
                    "SHORT_DESC", "岗位描述过短", CredibilityConstants.RISK_MEDIUM,
                    CredibilityConstants.PENALTY_MEDIUM, CredibilityConstants.EVIDENCE_QUOTE,
                    TextEvidence.head(description, 40),
                    "描述去空白后仅 " + length + " 字（阈值 " + CredibilityConstants.SHORT_DESC_MIN_LENGTH
                            + " 字），信息量不足以判断岗位真实性。"));
        }
    }

    private static void detectNoSkillTags(List<CredibilitySignal> signals, Long jobId, CredibilityContext ctx) {
        int count = ctx.skillCountOf(jobId);
        if (count == 0) {
            signals.add(new CredibilitySignal(
                    "NO_SKILL_TAGS", "无技能标签", CredibilityConstants.RISK_MEDIUM,
                    CredibilityConstants.PENALTY_MEDIUM, CredibilityConstants.EVIDENCE_ABSENCE,
                    "job_skill 表中 job_id=" + jobId + " 的技能记录数 = 0",
                    "没有可核对的技能要求，无法判断岗位的技术含量与要求是否匹配。这是信息缺失，不是造假证据。"));
        }
    }

    private static void detectRecruiterTitleMissing(List<CredibilitySignal> signals,
                                                    JobDescriptionParser.ParsedDescription desc) {
        if (desc == null || desc.getRecruiterTitle() == null) {
            signals.add(new CredibilitySignal(
                    "RECRUITER_TITLE_MISSING", "招聘者职位缺失", CredibilityConstants.RISK_MEDIUM,
                    CredibilityConstants.PENALTY_MEDIUM, CredibilityConstants.EVIDENCE_ABSENCE,
                    "描述中未解析出「职位：」字段（取自 job.description）",
                    "看不到招聘者在公司里的职务，无法判断是企业 HR、业务负责人还是第三方代招。"));
        }
    }

    private static void detectContactInDesc(List<CredibilitySignal> signals, String description, Long jobId) {
        if (description == null) {
            return;
        }
        // 只扫 description 正文。source_url 里的数字不在扫描范围内 —— 需求书明确要求区分二者。
        Matcher phone = PHONE.matcher(description);
        if (phone.find()) {
            addContactSignal(signals, "手机号", phone.group(),
                    TextEvidence.excerptAt(description, phone, TextEvidence.DEFAULT_RADIUS));
            return;
        }
        Matcher wechat = WECHAT.matcher(description);
        if (wechat.find()) {
            addContactSignal(signals, "微信号", wechat.group(),
                    TextEvidence.excerptAt(description, wechat, TextEvidence.DEFAULT_RADIUS));
            return;
        }
        Matcher qq = QQ.matcher(description);
        if (qq.find()) {
            addContactSignal(signals, "QQ 号", qq.group(),
                    TextEvidence.excerptAt(description, qq, TextEvidence.DEFAULT_RADIUS));
        }
    }

    private static void addContactSignal(List<CredibilitySignal> signals, String kind,
                                         String matched, String excerpt) {
        signals.add(new CredibilitySignal(
                "CONTACT_IN_DESC", "描述含联系方式", CredibilityConstants.RISK_MEDIUM,
                CredibilityConstants.PENALTY_MEDIUM, CredibilityConstants.EVIDENCE_QUOTE,
                excerpt,
                "正文出现" + kind + "（" + matched + "）。正规岗位一般走平台沟通，直接留私人联系方式需谨慎。"));
    }

    private static void detectIndustryNull(List<CredibilitySignal> signals, String industry) {
        if (industry == null || industry.isBlank()) {
            signals.add(new CredibilitySignal(
                    "INDUSTRY_NULL", "行业信息缺失", CredibilityConstants.RISK_MEDIUM,
                    CredibilityConstants.PENALTY_INDUSTRY_NULL, CredibilityConstants.EVIDENCE_ABSENCE,
                    "job.industry 为 NULL（该列后加，存量岗位未回填，不编造默认值）",
                    "行业为空是我们采集覆盖不足造成的，不是岗位的问题，因此只扣 "
                            + Math.abs(CredibilityConstants.PENALTY_INDUSTRY_NULL) + " 分，且不会单独改变等级。"));
        }
    }

    // ==================== 低风险 / 正向信号 ====================

    private static void detectNoFinancingInfo(List<CredibilitySignal> signals,
                                              JobDescriptionParser.ParsedDescription desc) {
        if (desc == null || desc.getFinancingStage() == null) {
            signals.add(new CredibilitySignal(
                    "NO_FINANCING_INFO", "融资阶段缺失", CredibilityConstants.RISK_LOW,
                    CredibilityConstants.PENALTY_LOW, CredibilityConstants.EVIDENCE_ABSENCE,
                    "描述中未解析出「融资阶段：」字段（取自 job.description）",
                    "缺少融资阶段，少一个判断公司稳定性的参考维度。仅轻微扣分。"));
        }
    }

    private static void detectDupPosts(List<CredibilitySignal> signals, String companyName,
                                       String title, CredibilityContext ctx) {
        if (companyName == null || title == null) {
            return;
        }
        int count = ctx.dupCountOf(companyName, title);
        if (count >= CredibilityConstants.DUP_POSTS_THRESHOLD) {
            signals.add(new CredibilitySignal(
                    "DUP_COMPANY_MANY_POSTS", "同公司同名岗位重复发布", CredibilityConstants.RISK_LOW,
                    CredibilityConstants.PENALTY_LOW, CredibilityConstants.EVIDENCE_QUOTE,
                    "company_name=" + companyName + "，title=" + title + "，在招 " + count + " 条",
                    "同一公司同一岗位名挂了 " + count + " 条，常见于批量招人或长期挂岗，实际在招人数可能与展示不符。"));
        }
    }

    private static void detectCompleteProfile(List<CredibilitySignal> signals,
                                              com.smartrecruit.job.entity.Job job,
                                              JobDescriptionParser.ParsedDescription desc,
                                              CredibilityContext ctx) {
        String industry = industryOf(job, desc);
        String scale = scaleTextOf(job, desc);
        int skillCount = ctx.skillCountOf(job.getId());
        int descLength = TextEvidence.lengthWithoutWhitespace(job.getDescription());

        boolean complete = industry != null && scale != null
                && skillCount > 0 && descLength >= CredibilityConstants.COMPLETE_DESC_MIN_LENGTH;
        if (complete) {
            signals.add(new CredibilitySignal(
                    "COMPLETE_PROFILE", "资料完整", CredibilityConstants.RISK_POSITIVE,
                    CredibilityConstants.BONUS_POSITIVE, CredibilityConstants.EVIDENCE_QUOTE,
                    "行业=" + industry + "；规模=" + scale + "；技能标签 " + skillCount
                            + " 个；描述 " + descLength + " 字",
                    "行业、规模、技能、描述四项齐全，可核对的信息充分。"));
        }
    }

    private static void detectVerifiedSource(List<CredibilitySignal> signals, String sourceUrl,
                                             CredibilityContext ctx) {
        if (sourceUrl == null || sourceUrl.isBlank()) {
            return;
        }
        String hash = DigestUtils.md5DigestAsHex(sourceUrl.getBytes(StandardCharsets.UTF_8));
        if (ctx.hasSpiderRecord(hash)) {
            signals.add(new CredibilitySignal(
                    "VERIFIED_SOURCE", "可溯源到采集记录", CredibilityConstants.RISK_POSITIVE,
                    CredibilityConstants.BONUS_POSITIVE, CredibilityConstants.EVIDENCE_QUOTE,
                    "spider_log.url_hash = md5(source_url) 命中（" + hash.substring(0, 8) + "…）",
                    "这条岗位确实由本系统从招聘平台采集入库，来源可追溯。"
                            + "注意：这只证明来自真实采集，不证明公司本身的真实性。"));
        }
    }

    // ==================== T29：工商主体核验信号 ====================

    /**
     * 把工商核验结论翻成可信度信号。
     *
     * <p><b>这个方法最重要的行为是"什么都不做"：</b>{@code verification} 为 null
     * 或状态为 {@code UNCHECKED}（用户没点过核验）时直接返回，一条信号都不产生。
     * 这正是需求书约束 6 要的"未核验时现有 L1–L5 分布一字不变"——
     * 靠的不是小心翼翼，而是<b>结构上就没有可变的路径</b>。
     *
     * <p>另一个关键区分：{@code NOT_FOUND}（工商库里没有这家）与
     * {@code UNKNOWN}（我们没查成）走完全不同的分支。前者是一条高风险信号，
     * 后者是一条 0 分信号 —— 把"我们的故障"记成"对方的可疑"是最不该犯的错。
     */
    private static void detectCompanyVerification(List<CredibilitySignal> signals, String companyName,
                                                  String companyScale, CompanyVerification verification) {
        if (verification == null) {
            return;
        }
        String status = verification.getStatus();
        if (status == null || CompanyVerifyConstants.STATUS_UNCHECKED.equals(status)) {
            return;
        }
        String subject = companyName == null || companyName.isBlank()
                ? "该岗位公司" : "「" + companyName + "」";

        // ---------- 无法核验：0 分，只说明情况 ----------
        if (CompanyVerifyConstants.STATUS_UNKNOWN.equals(status)) {
            signals.add(new CredibilitySignal(
                    CredibilityConstants.SIG_VERIFY_UNAVAILABLE, "工商核验不可用", CredibilityConstants.RISK_LOW,
                    0, CredibilityConstants.EVIDENCE_ABSENCE,
                    subject + " 未取得工商登记数据：" + safeText(verification.getNote()),
                    "本次未能核验（未登录/超时/限流，或公司名为匿名写法）。"
                            + "这不代表公司有问题，因此不扣分。"));
            return;
        }

        // ---------- 查无此企业：高风险 ----------
        if (CompanyVerifyConstants.STATUS_NOT_FOUND.equals(status)) {
            signals.add(new CredibilitySignal(
                    CredibilityConstants.SIG_COMPANY_NOT_FOUND, "工商查无此企业", CredibilityConstants.RISK_HIGH,
                    CredibilityConstants.PENALTY_HIGH, CredibilityConstants.EVIDENCE_EXTERNAL,
                    "天眼AI 锚定" + subject + " 返回 0 条候选（" + safeText(verification.getMatchReason()) + "）",
                    "工商登记库里检索不到该主体。这不等于公司在造假 —— "
                            + "也可能是岗位上的名字与登记全名差异过大。建议用官方公示系统人工确认。"));
            return;
        }

        // ---------- 登记状态 ----------
        String regKind = CompanyVerifyConstants.regStatusKind(verification.getRegStatus());
        if ("ABNORMAL".equals(regKind)) {
            signals.add(new CredibilitySignal(
                    CredibilityConstants.SIG_COMPANY_STATUS_ABNORMAL, "企业登记状态异常",
                    CredibilityConstants.RISK_HIGH, CredibilityConstants.PENALTY_HIGH,
                    CredibilityConstants.EVIDENCE_EXTERNAL,
                    "工商登记状态 = " + safeText(verification.getRegStatus())
                            + "（主体：" + safeText(verification.getMatchedName()) + "）",
                    "该主体已处于「" + safeText(verification.getRegStatus())
                            + "」状态，不再是正常经营主体。投递前务必确认用工主体到底是谁。"));
        } else if ("NORMAL".equals(regKind)) {
            signals.add(new CredibilitySignal(
                    CredibilityConstants.SIG_COMPANY_VERIFIED, "工商主体已核验", CredibilityConstants.RISK_POSITIVE,
                    CredibilityConstants.BONUS_POSITIVE, CredibilityConstants.EVIDENCE_EXTERNAL,
                    "登记状态 = " + verification.getRegStatus()
                            + "；主体：" + safeText(verification.getMatchedName())
                            + "；统一社会信用代码：" + safeText(verification.getCreditCode()),
                    "已在工商登记库锚定到唯一主体且状态正常，公司主体真实存在。"
                            + "注意：这只证明公司存在，不证明这个岗位是真的。"));
        }

        // ---------- 劳务派遣 / 职业中介牌照 ----------
        if (verification.isStaffingLicense()) {
            signals.add(new CredibilitySignal(
                    CredibilityConstants.SIG_STAFFING_LICENSE, "含劳务派遣/职业中介牌照",
                    CredibilityConstants.RISK_HIGH, CredibilityConstants.PENALTY_HIGH,
                    CredibilityConstants.EVIDENCE_EXTERNAL,
                    safeText(verification.getLicenseEvidence()),
                    "经营范围「许可项目」含「" + String.join(" / ", verification.getStaffingTerms())
                            + "」，该公司可合法开展职业中介与劳务派遣业务。"
                            + "持牌本身完全合法，但它意味着这个岗位可能是「派遣岗或代招岗」 —— "
                            + "建议问清劳动合同签在哪家公司、实际用工单位是谁、社保由谁缴纳。"));
        }

        // ---------- 名称差异 ----------
        if (verification.isNameMismatch()) {
            signals.add(new CredibilitySignal(
                    CredibilityConstants.SIG_COMPANY_NAME_MISMATCH, "公司名与工商全名不符",
                    CredibilityConstants.RISK_MEDIUM, CredibilityConstants.PENALTY_MEDIUM,
                    CredibilityConstants.EVIDENCE_EXTERNAL,
                    "岗位公司名：" + subject + "；工商登记全名：" + safeText(verification.getMatchedName()),
                    "两处名称差异较大，可能只是使用简称，也可能是岗位挂在了关联主体名下。"));
        }

        // ---------- 规模不符 ----------
        int claimedRank = scaleRank(companyScale);
        int actualRank = scaleRank(verification.getStaffNumRange());
        if (claimedRank > 0 && actualRank > 0
                && Math.abs(claimedRank - actualRank) >= CredibilityConstants.STAFF_SIZE_MISMATCH_LEVELS) {
            signals.add(new CredibilitySignal(
                    CredibilityConstants.SIG_STAFF_SIZE_MISMATCH, "规模与工商参保不符",
                    CredibilityConstants.RISK_MEDIUM, CredibilityConstants.PENALTY_MEDIUM,
                    CredibilityConstants.EVIDENCE_EXTERNAL,
                    "岗位声称规模：" + companyScale + "；工商参保规模：" + verification.getStaffNumRange()
                            + "（跨 " + Math.abs(claimedRank - actualRank) + " 档）",
                    "岗位写的规模与工商社保参保人数相差 " + Math.abs(claimedRank - actualRank)
                            + " 个档位。工商口径可能滞后（年报数据），因此只作为中等风险提示。"));
        }
    }

    /** null 安全的取证文本：缺失时给一个明确的占位符，而不是让 matchedText 变成 "null"。 */
    private static String safeText(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }

    // ==================== 定档与工具 ====================

    private static String levelOf(int score) {
        if (score >= CredibilityConstants.L1_MIN) {
            return CredibilityConstants.L1;
        }
        if (score >= CredibilityConstants.L2_MIN) {
            return CredibilityConstants.L2;
        }
        if (score >= CredibilityConstants.L3_MIN) {
            return CredibilityConstants.L3;
        }
        if (score >= CredibilityConstants.L4_MIN) {
            return CredibilityConstants.L4;
        }
        return CredibilityConstants.L5;
    }

    private static String labelOf(int score) {
        return labelOfLevel(levelOf(score));
    }

    /**
     * 按等级取文案。硬闸门改过等级之后必须用它重取，否则档位与文案会对不上。
     *
     * <p><b>T96：改为 public</b> —— 批量接口从库里读回 {@code credibility_level} 之后，
     * 需要把等级翻回文案。这里<b>只改可见性，逻辑一字未动</b>：让批量路径复用同一个
     * 映射，而不是在别处再写一份 switch（写两份 = 两份迟早漂移，
     * 表现为"列表 L2·基本可信、批量 L2·信息完整可信"这种最难查的不一致）。
     */
    public static String labelOfLevel(String level) {
        switch (level) {
            case CredibilityConstants.L1:
                return CredibilityConstants.L1_LABEL;
            case CredibilityConstants.L2:
                return CredibilityConstants.L2_LABEL;
            case CredibilityConstants.L3:
                return CredibilityConstants.L3_LABEL;
            case CredibilityConstants.L4:
                return CredibilityConstants.L4_LABEL;
            default:
                return CredibilityConstants.L5_LABEL;
        }
    }

    /** 是否命中至少一条高风险信号。 */
    private static boolean hasHighRiskSignal(List<CredibilitySignal> signals) {
        for (CredibilitySignal signal : signals) {
            if (CredibilityConstants.RISK_HIGH.equals(signal.getRiskLevel())) {
                return true;
            }
        }
        return false;
    }

    /** a 是否严格好于 b（L1 好于 L2 好于 …）。 */
    private static boolean betterThan(String a, String b) {
        return rankOf(a) < rankOf(b);
    }

    private static int rankOf(String level) {
        switch (level) {
            case CredibilityConstants.L1:
                return 1;
            case CredibilityConstants.L2:
                return 2;
            case CredibilityConstants.L3:
                return 3;
            case CredibilityConstants.L4:
                return 4;
            default:
                return 5;
        }
    }

    /** 负向信号里是否<b>只有</b> INDUSTRY_NULL 一条。是则触发 L3 保底。 */
    private static boolean isOnlyIndustryNullNegative(List<CredibilitySignal> signals) {
        boolean hasIndustryNull = false;
        boolean hasOtherNegative = false;
        for (CredibilitySignal signal : signals) {
            if (signal.getDelta() >= 0) {
                continue;
            }
            if ("INDUSTRY_NULL".equals(signal.getCode())) {
                hasIndustryNull = true;
            } else {
                hasOtherNegative = true;
            }
        }
        return hasIndustryNull && !hasOtherNegative;
    }

    /**
     * 解析薪资区间为 [下限, 上限]（单位 K）。
     *
     * @return 解析成功返回长度为 2 的数组；"面议"、单位不是 K、格式不符一律返回 null
     *         —— 解析不出来就不参与判定，<b>绝不用估算值凑数</b>。
     */
    static double[] parseSalaryK(String salaryRange) {
        if (salaryRange == null) {
            return null;
        }
        Matcher range = SALARY_RANGE.matcher(salaryRange);
        if (range.find()) {
            double min = Double.parseDouble(range.group(1));
            double max = Double.parseDouble(range.group(2));
            if (max < min) {
                double t = min;
                min = max;
                max = t;
            }
            return new double[]{min, max};
        }
        Matcher single = SALARY_SINGLE.matcher(salaryRange);
        if (single.find()) {
            double value = Double.parseDouble(single.group(1));
            return new double[]{value, value};
        }
        return null;
    }

    /**
     * 规模档位序号：0-20人=1，20-99人=2，100-499人=3，500-999人=4，
     * 1000-9999人=5，10000人以上=6；认不出返回 0。
     *
     * <p>优先取 job.company_scale 列（采集端直接给的结构化值），为 NULL 时退回描述里
     * 解析出的「规模：」。二者都没有时返回 0，相关信号跳过。
     */
    static int scaleOf(com.smartrecruit.job.entity.Job job, JobDescriptionParser.ParsedDescription desc) {
        int rank = scaleRank(job == null ? null : job.getCompanyScale());
        if (rank > 0) {
            return rank;
        }
        return scaleRank(desc == null ? null : desc.getDescriptionScale());
    }

    private static int scaleRank(String scale) {
        if (scale == null) {
            return 0;
        }
        String value = scale.trim();
        switch (value) {
            case "0-20人":
                return 1;
            case "20-99人":
                return 2;
            case "100-499人":
                return 3;
            case "500-999人":
                return 4;
            case "1000-9999人":
                return 5;
            case "10000人以上":
                return 6;
            default:
                return 0;
        }
    }

    private static String industryOf(com.smartrecruit.job.entity.Job job,
                                     JobDescriptionParser.ParsedDescription desc) {
        if (job != null && job.getIndustry() != null && !job.getIndustry().isBlank()) {
            return job.getIndustry();
        }
        return desc == null ? null : desc.getDescriptionIndustry();
    }

    private static String scaleTextOf(com.smartrecruit.job.entity.Job job,
                                      JobDescriptionParser.ParsedDescription desc) {
        if (job != null && job.getCompanyScale() != null && !job.getCompanyScale().isBlank()) {
            return job.getCompanyScale();
        }
        return desc == null ? null : desc.getDescriptionScale();
    }

    /** 从多分组的年限正则里取第一个非空的数字分组。 */
    private static int firstNonEmptyGroup(Matcher matcher) {
        for (int i = 1; i <= matcher.groupCount(); i++) {
            String group = matcher.group(i);
            if (group != null && !group.isEmpty()) {
                return Integer.parseInt(group);
            }
        }
        return 0;
    }
}
