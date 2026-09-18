package com.smartrecruit.job.company;

import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 {@code tyc} CLI 的工商主体核验实现（混合方案的第③层）。
 *
 * <p><b>两段式核验，缺一不可：</b>
 * <pre>
 * ① 锚定  tyc company companies "&lt;库内简称&gt;" --md
 *         库里存的是「慧博云通」这种简称，直接查登记会返回空
 *         （DSH 实测：直接 registration-info「慧博云通」→ {"_empty":true}）
 * ② 登记  tyc company registration-info "&lt;工商全名&gt;" --md
 * </pre>
 * 实测「慧博云通」锚定出 <b>162 家</b>候选，所以第①步的核心不是"搜一下"，
 * 而是<b>从一堆同名/同前缀主体里选出正确的那一个</b>，且必须能说出选它的理由。
 * 选错主体的后果比不选更糟 —— 会拿别家公司的登记状态去评价这家公司。
 *
 * <p><b>选主体规则（照需求书 §3.2，按顺序）：</b>
 * ① {@code matchType=公司名称匹配} 优先；
 * ② 名称与库内名<b>前缀一致</b>者优先；
 * ③ 城市一致者优先；
 * ④ 仍多个 → 取<b>名称最短</b>者，并标注"候选不唯一"。
 *
 * <p>关于第③条：锚定接口返回的表里<b>没有城市列</b>（列是 companyType / creditCode /
 * establishTime / id / legalPersonName / matchType / name / regCapital / regStatus），
 * 所以城市这一条在这一层拿不到数据，实际被跳过。这与实现在报告里如实写明，
 * 而不是假装用上了。
 */
@Slf4j
public class TycCliCompanyVerifier implements CompanyVerifier {

    /** 锚定命令前缀。 */
    private static final List<String> ANCHOR_COMMAND = List.of("company", "companies");
    /** 登记命令前缀。 */
    private static final List<String> REGISTRATION_COMMAND = List.of("company", "registration-info");
    /** 让 CLI 输出 Markdown 表。 */
    private static final String FLAG_MD = "--md";

    /** 锚定与登记各是 CLI 的一次能力调用。 */
    public static final int CALLS_WHEN_MISS = 2;

    private final TycCliRunner runner;

    public TycCliCompanyVerifier(TycCliRunner runner) {
        this.runner = runner;
    }

    @Override
    public CompanyVerification verify(String companyName) {
        if (companyName == null || companyName.isBlank()) {
            return CompanyVerification.unavailable(null, "公司名为空，无法核验。");
        }
        String name = companyName.trim();

        // 约束 4：匿名公司名不调 CLI。放在最前面，一次网络都不发。
        if (!CompanyNameHeuristics.isVerifiable(name)) {
            log.info("公司名「{}」为匿名/占位写法，跳过 CLI 调用（零额度消耗）", name);
            return CompanyVerification.unavailable(name, CompanyVerifyConstants.NOTE_ANONYMOUS);
        }

        // ---------- ① 锚定 ----------
        List<String> anchorArgs = new ArrayList<>(ANCHOR_COMMAND);
        anchorArgs.add(name);
        anchorArgs.add(FLAG_MD);
        TycCliRunner.CallResult anchor = runner.run(anchorArgs);
        if (!anchor.isOk()) {
            return CompanyVerification.unavailable(name, anchor.getErrorNote());
        }

        List<MarkdownTable.Block> anchorBlocks = MarkdownTable.parse(anchor.getMarkdown());
        List<Candidate> candidates = parseCandidates(anchorBlocks);
        int candidateCount = parseIntQuietly(
                MarkdownTable.findTwoColumnValue(anchorBlocks, "total"), candidates.size());

        // 锚定 0 条 → 工商库里没有这家（注意：这与"无法核验"是两回事）
        if (candidates.isEmpty()) {
            CompanyVerification notFound = CompanyVerification.unchecked(name);
            notFound.setStatus(CompanyVerifyConstants.STATUS_NOT_FOUND);
            notFound.setSource(CompanyVerifyConstants.SOURCE_TYC_CLI);
            notFound.setCheckedAt(LocalDateTime.now());
            notFound.setCandidateCount(candidateCount);
            notFound.setMatchReason("锚定「" + name + "」返回 0 条候选");
            notFound.setNote("工商登记库里检索不到「" + name + "」。可能是简称与全名差异过大，"
                    + "也可能是该主体未在登记库中；建议用官方公示系统人工确认。");
            return notFound;
        }

        Selection selection = select(name, candidates);

        // ---------- ② 登记 ----------
        List<String> regArgs = new ArrayList<>(REGISTRATION_COMMAND);
        regArgs.add(selection.candidate.name);
        regArgs.add(FLAG_MD);
        TycCliRunner.CallResult registration = runner.run(regArgs);
        if (!registration.isOk()) {
            // 锚定成功但登记失败：仍算"没查成"，不拿部分数据下结论
            CompanyVerification failed = CompanyVerification.unavailable(name, registration.getErrorNote());
            failed.setMatchedName(selection.candidate.name);
            failed.setCandidateCount(candidateCount);
            failed.setMatchReason(selection.reason);
            return failed;
        }

        return buildVerification(name, selection, candidateCount, registration.getMarkdown());
    }

    // ==================== 解析 ====================

    /** 锚定结果里的一条候选主体。 */
    static final class Candidate {
        String name = "";
        String creditCode = "";
        String matchType = "";
        String regStatus = "";
        String legalPersonName = "";
        String regCapital = "";
        String establishTime = "";
    }

    /** 锚定输出里的候选列表（列名固定，见类注释）。 */
    static List<Candidate> parseCandidates(List<MarkdownTable.Block> blocks) {
        List<Candidate> list = new ArrayList<>();
        MarkdownTable.Block items = MarkdownTable.findBlockWithColumn(blocks, "matchType");
        if (items == null) {
            return list;
        }
        for (Map<String, String> row : rowsOf(items)) {
            String candidateName = value(row, "name");
            if (candidateName == null || candidateName.isBlank()) {
                continue;
            }
            Candidate candidate = new Candidate();
            candidate.name = candidateName;
            candidate.creditCode = nullToEmpty(value(row, "creditCode"));
            candidate.matchType = nullToEmpty(value(row, "matchType"));
            candidate.regStatus = nullToEmpty(value(row, "regStatus"));
            candidate.legalPersonName = nullToEmpty(value(row, "legalPersonName"));
            candidate.regCapital = nullToEmpty(value(row, "regCapital"));
            candidate.establishTime = nullToEmpty(value(row, "establishTime"));
            list.add(candidate);
        }
        return list;
    }

    private static List<Map<String, String>> rowsOf(MarkdownTable.Block block) {
        List<Map<String, String>> rows = new ArrayList<>();
        for (int i = 0; i < block.getRows().size(); i++) {
            rows.add(block.rowAsMap(i));
        }
        return rows;
    }

    /** 表头名可能大小写不一致，取的时候宽容一点。 */
    private static String value(Map<String, String> row, String key) {
        String direct = row.get(key);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, String> entry : row.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    // ==================== 选主体 ====================

    /** 选中结果 + 可复核的理由。 */
    static final class Selection {
        final Candidate candidate;
        final String reason;

        Selection(Candidate candidate, String reason) {
            this.candidate = candidate;
            this.reason = reason;
        }
    }

    /**
     * 从候选里选主体。规则见类注释，按 ①②④ 顺序（③ 因缺数据跳过）。
     *
     * <p>理由字符串是<b>给用户看的</b>：必须能让人自己回去核对，而不是"程序选的"。
     */
    static Selection select(String libraryName, List<Candidate> candidates) {
        List<Candidate> pool = candidates;
        StringBuilder reason = new StringBuilder();

        // ① matchType=公司名称匹配 优先
        List<Candidate> exact = filter(pool, c -> c.matchType.contains("公司名称匹配"));
        if (!exact.isEmpty() && exact.size() < pool.size()) {
            reason.append("共 ").append(pool.size())
                    .append(" 条可见候选中 ").append(exact.size()).append(" 条 matchType=公司名称匹配；");
            pool = exact;
        } else if (!exact.isEmpty() && exact.size() == pool.size()) {
            reason.append("共 ").append(pool.size()).append(" 条候选均为 matchType=公司名称匹配；");
        }

        // ② 名称与库内名前缀一致者优先
        List<Candidate> prefixed = filter(pool, c -> c.name.startsWith(libraryName));
        if (!prefixed.isEmpty()) {
            reason.append("其中 ").append(prefixed.size())
                    .append(" 条以「").append(libraryName).append("」开头；");
            pool = prefixed;
        }

        // ③ 城市一致 —— 锚定输出表里没有城市列，此层拿不到该数据，跳过。
        //    （需求书要求写明"做没做"，这里如实跳过而不是假装做了）

        // ④ 仍多个 → 取名称最短者
        Candidate best = pool.get(0);
        for (Candidate candidate : pool) {
            if (candidate.name.length() < best.name.length()) {
                best = candidate;
            }
        }
        reason.append("取名称最短者「").append(best.name).append("」（")
                .append(best.name.length()).append(" 字，creditCode=")
                .append(best.creditCode.isEmpty() ? "无" : best.creditCode).append("）");
        return new Selection(best, reason.toString());
    }

    private static List<Candidate> filter(List<Candidate> list, java.util.function.Predicate<Candidate> test) {
        List<Candidate> result = new ArrayList<>();
        for (Candidate candidate : list) {
            if (test.test(candidate)) {
                result.add(candidate);
            }
        }
        return result;
    }

    // ==================== 组装结论 ====================

    /**
     * 用登记信息组装最终结论。
     *
     * <p><b>结论优先级：状态异常 &gt; 含劳务派遣牌照 &gt; 已核验。</b>
     * 一家已注销的公司又持有派遣牌照时，先告诉用户"注销"——那才是决定要不要投递的事。
     *
     * <p>而 {@code STAFFING_LICENSE} 作为<b>信号</b>是独立于结论的：
     * 只要经营范围里真有牌照就记一条，因为那是一个事实，不该因为结论被别的状态占了就丢。
     */
    private CompanyVerification buildVerification(String libraryName, Selection selection,
                                                 int candidateCount, String markdown) {
        List<MarkdownTable.Block> blocks = MarkdownTable.parse(markdown);
        String baseCell = MarkdownTable.findTwoColumnValue(blocks, "base");
        Map<String, String> base = MarkdownTable.parseKeyValueCell(baseCell);

        String matchedName = firstNonBlank(base.get("name"), selection.candidate.name);
        String regStatus = firstNonBlank(base.get("regStatus"), selection.candidate.regStatus);
        String businessScope = base.get("businessScope");

        CompanyVerification verification = CompanyVerification.unchecked(libraryName);
        verification.setMatchedName(matchedName);
        verification.setCreditCode(firstNonBlank(base.get("creditCode"), selection.candidate.creditCode));
        verification.setRegStatus(regStatus);
        verification.setStaffNumRange(base.get("staffNumRange"));
        verification.setLegalPerson(firstNonBlank(base.get("legalPersonName"),
                selection.candidate.legalPersonName));
        verification.setEstablishedAt(firstNonBlank(base.get("estiblishTime"),
                base.get("establishTime"), selection.candidate.establishTime));
        verification.setRegCapital(firstNonBlank(base.get("regCapital"), selection.candidate.regCapital));
        verification.setBusinessScopeExcerpt(
                CompanyVerifyConstants.excerpt(businessScope, 0, CompanyVerifyConstants.COL_BUSINESS_SCOPE));
        verification.setSource(CompanyVerifyConstants.SOURCE_TYC_CLI);
        verification.setCheckedAt(LocalDateTime.now());
        verification.setCandidateCount(candidateCount);
        verification.setAmbiguous(candidateCount > 1);
        verification.setMatchReason(selection.reason);

        // 经营范围里的派遣 / 职业中介牌照
        List<String> terms = CompanyVerifyConstants.staffingLicenseTerms(businessScope);
        verification.setStaffingTerms(terms);
        if (!terms.isEmpty()) {
            verification.setLicenseEvidence(
                    CompanyVerifyConstants.licenseEvidence(businessScope, terms.get(0)));
        }

        // 岗位公司名 vs 工商全名的差异
        verification.setNameMismatch(!CompanyNameHeuristics.looksLikeSameCompany(libraryName, matchedName));

        // 结论码
        String kind = CompanyVerifyConstants.regStatusKind(regStatus);
        if ("ABNORMAL".equals(kind)) {
            verification.setStatus(CompanyVerifyConstants.STATUS_ABNORMAL);
            verification.setNote("工商登记状态为「" + regStatus + "」，该主体已不在正常经营状态。");
        } else if (!terms.isEmpty()) {
            verification.setStatus(CompanyVerifyConstants.STATUS_STAFFING);
            verification.setNote("经营范围「许可项目」中含 " + String.join(" / ", terms)
                    + "，可开展职业中介与劳务派遣业务。这不等于该岗位是虚假岗位，"
                    + "但这类公司常以派遣/代招方式用人，投递前建议问清劳动关系归属与用工主体。");
        } else if ("NORMAL".equals(kind)) {
            verification.setStatus(CompanyVerifyConstants.STATUS_VERIFIED);
            verification.setNote("已锚定到唯一工商主体，登记状态「" + regStatus + "」。");
        } else {
            // 状态码不在我们认识的两组里：不硬判正常，也不硬判异常，如实把原文带出来
            verification.setStatus(CompanyVerifyConstants.STATUS_VERIFIED);
            verification.setNote("已锚定到工商主体，登记状态为「" + regStatus
                    + "」（不在预设的正常/异常词表内，未作倾向性判定）。");
        }

        verification.setRawExcerpt(CompanyVerifyConstants.fit(
                "regStatus=" + regStatus + "；staffNumRange=" + base.get("staffNumRange")
                        + "；legalPersonName=" + base.get("legalPersonName")
                        + "；estiblishTime=" + base.get("estiblishTime")
                        + "；regCapital=" + base.get("regCapital"),
                CompanyVerifyConstants.COL_RAW_EXCERPT));
        return verification;
    }

    // ==================== 小工具 ====================

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank() && !"-".equals(value.trim())) {
                return value.trim();
            }
        }
        return null;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static int parseIntQuietly(String text, int fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
