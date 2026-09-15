package com.smartrecruit.job.employer;

import com.smartrecruit.job.util.JobDescriptionParser;
import com.smartrecruit.job.util.TextEvidence;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;

/**
 * 招聘方身份分类器：把一条岗位判成 企业直招 / 猎头代招 / 人力服务 / 外包驻场 / 未识别。
 *
 * <p><b>这是"标注"，不是"判定"。</b>需求书 §2.1 的定位必须守住：我们只是在说
 * "从已有文本看，这个岗位的招聘方属于哪一类"，<b>不是在说"这家公司有问题"</b>。
 * 猎头代招和人力服务都是合法业态，把它们标出来是为了让用户<b>知情后自己选</b>，
 * 不是为了给岗位打差评。这一点会同时体现在可信度评分里（见
 * {@code CredibilityConstants} 关于 HEADHUNTER_POST 的说明）。
 *
 * <p><b>优先级：OUTSOURCING &gt; STAFFING &gt; HEADHUNTER &gt; DIRECT</b>。
 * 为什么是这个顺序：外包是<b>用工性质</b>（劳动关系在哪），人力服务是<b>机构性质</b>
 * （招聘方是什么公司），猎头是<b>单次行为</b>（这一岗是谁在招）。越靠前越靠近
 * "这个岗位本身是什么"，也越难被后续信息推翻 —— 一家人力公司发的外包岗，
 * 对用户来说首先应该知道它是外包。
 *
 * <p><b>多条命中时全部保留</b>：{@code evidenceList} 会带上所有命中的规则，
 * 而不是只留优先级最高的那条。理由是可解释性 —— 用户有权知道"这条同时命中了三条规则，
 * 我们取了最重的一条"。
 *
 * <p><b>任何输入都不抛异常</b>：字段为 null 时对应规则直接跳过，最后降级为 UNKNOWN。
 */
public final class EmployerTypeClassifier {

    private EmployerTypeClassifier() {
    }

    /**
     * 对一条岗位做身份分类。
     *
     * @param title       岗位标题，允许 null
     * @param companyName 公司名，允许 null
     * @param industry    行业（job.industry 列），允许 null
     * @param description 岗位描述原文，允许 null
     * @return 分类结果，永不为 null
     */
    public static EmployerTypeResult classify(String title, String companyName,
                                              String industry, String description) {
        JobDescriptionParser.ParsedDescription parsed = JobDescriptionParser.parse(description);
        return classify(title, companyName, industry, description, parsed);
    }

    /**
     * 同一条岗位的批量分类入口：描述只需解析一次，供列表页逐条复用，避免重复切字符串。
     */
    public static EmployerTypeResult classify(String title, String companyName, String industry,
                                              String description,
                                              JobDescriptionParser.ParsedDescription parsed) {
        List<EmployerEvidence> outEvidences = new ArrayList<>();
        List<EmployerEvidence> staffingEvidences = new ArrayList<>();
        List<EmployerEvidence> headhunterEvidences = new ArrayList<>();
        List<EmployerEvidence> directEvidences = new ArrayList<>();

        String recruiterTitle = parsed == null ? null : parsed.getRecruiterTitle();

        // ---------- 外包 / 驻场 ----------
        String outInTitle = TextEvidence.findFirstKeyword(title, EmployerTypeConstants.OUTSOURCING_KEYWORDS);
        if (outInTitle != null) {
            outEvidences.add(new EmployerEvidence(
                    EmployerTypeConstants.RULE_OUTSOURCING_TITLE,
                    "标题含「" + outInTitle + "」",
                    "title",
                    TextEvidence.excerpt(title, outInTitle, TextEvidence.DEFAULT_RADIUS)));
        }
        String outInDesc = TextEvidence.findFirstKeyword(description, EmployerTypeConstants.OUTSOURCING_KEYWORDS);
        if (outInDesc != null) {
            outEvidences.add(new EmployerEvidence(
                    EmployerTypeConstants.RULE_OUTSOURCING_DESC,
                    "描述含「" + outInDesc + "」",
                    "description",
                    TextEvidence.excerpt(description, outInDesc, TextEvidence.DEFAULT_RADIUS)));
        }
        String vendor = TextEvidence.findFirstKeyword(companyName, EmployerTypeConstants.KNOWN_OUTSOURCING_VENDORS);
        if (vendor != null) {
            outEvidences.add(new EmployerEvidence(
                    EmployerTypeConstants.RULE_OUTSOURCING_VENDOR,
                    "公司名「" + companyName + "」属于已知外包服务商清单（命中：" + vendor + "）",
                    "company_name",
                    companyName));
        }

        // ---------- 人力 / 人才服务 ----------
        if (EmployerTypeConstants.STAFFING_INDUSTRY.equals(industry)) {
            staffingEvidences.add(new EmployerEvidence(
                    EmployerTypeConstants.RULE_STAFFING_INDUSTRY,
                    "行业为「" + EmployerTypeConstants.STAFFING_INDUSTRY + "」",
                    "industry",
                    industry));
        }
        String staffingWord = TextEvidence.findFirstKeyword(companyName, EmployerTypeConstants.STAFFING_COMPANY_KEYWORDS);
        if (staffingWord != null) {
            staffingEvidences.add(new EmployerEvidence(
                    EmployerTypeConstants.RULE_STAFFING_COMPANY,
                    "公司名含「" + staffingWord + "」",
                    "company_name",
                    TextEvidence.excerpt(companyName, staffingWord, TextEvidence.DEFAULT_RADIUS)));
        }

        // ---------- 猎头代招 ----------
        String hunterWord = TextEvidence.findFirstKeyword(recruiterTitle, EmployerTypeConstants.HEADHUNTER_TITLE_KEYWORDS);
        if (hunterWord != null) {
            headhunterEvidences.add(new EmployerEvidence(
                    EmployerTypeConstants.RULE_HEADHUNTER_TITLE,
                    "招聘者职位为「" + recruiterTitle + "」，含「" + hunterWord + "」",
                    "description",
                    TextEvidence.excerpt(description, recruiterTitle, TextEvidence.DEFAULT_RADIUS)));
        }
        if (companyName != null) {
            Matcher anon = EmployerTypeConstants.ANON_COMPANY_PATTERN.matcher(companyName);
            if (anon.find()) {
                headhunterEvidences.add(new EmployerEvidence(
                        EmployerTypeConstants.RULE_HEADHUNTER_ANON,
                        "公司名为匿名化名称（BOSS 对部分代招岗位隐藏真实公司名）",
                        "company_name",
                        companyName));
            }
        }

        // ---------- 企业直招 ----------
        // 只有当招聘者职位是企业内职务（不含人力/猎头/外包信号）时才判 DIRECT。
        // 为什么不无条件默认：那样 UNKNOWN 永远不会出现，"未识别"就成了一个假的分类。
        // 解析不出职位时诚实返回 UNKNOWN —— 这是数据缺口，该让用户看见。
        if (recruiterTitle != null) {
            boolean polluted = TextEvidence.findFirstKeyword(
                            recruiterTitle, EmployerTypeConstants.STAFFING_COMPANY_KEYWORDS) != null
                    || TextEvidence.findFirstKeyword(
                            recruiterTitle, EmployerTypeConstants.OUTSOURCING_KEYWORDS) != null;
            if (!polluted) {
                directEvidences.add(new EmployerEvidence(
                        EmployerTypeConstants.RULE_DIRECT_TITLE,
                        "招聘者职位为「" + recruiterTitle + "」，属企业内职务，且不含人力/猎头/外包信号",
                        "description",
                        TextEvidence.excerpt(description, recruiterTitle, TextEvidence.DEFAULT_RADIUS)));
            }
        } else {
            directEvidences.add(new EmployerEvidence(
                    EmployerTypeConstants.RULE_UNKNOWN_NO_TITLE,
                    "描述中未解析出「职位：」，无法判断招聘方身份",
                    "description",
                    null));
        }

        EmployerTypeResult result = new EmployerTypeResult();
        if (!outEvidences.isEmpty()) {
            result.setType(EmployerTypeConstants.OUTSOURCING);
        } else if (!staffingEvidences.isEmpty()) {
            result.setType(EmployerTypeConstants.STAFFING);
        } else if (!headhunterEvidences.isEmpty()) {
            result.setType(EmployerTypeConstants.HEADHUNTER);
        } else if (recruiterTitle != null) {
            result.setType(EmployerTypeConstants.DIRECT);
        } else {
            result.setType(EmployerTypeConstants.UNKNOWN);
        }
        result.setLabel(EmployerTypeConstants.labelOf(result.getType()));

        // 全部命中依据都保留：优先级只决定最终取哪个 type，不删证据
        List<EmployerEvidence> all = new ArrayList<>(outEvidences);
        all.addAll(staffingEvidences);
        all.addAll(headhunterEvidences);
        all.addAll(directEvidences);
        result.setEvidenceList(all);

        // 主依据 = 与最终 type 对应的那一组里的第一条，供前端一行展示
        List<EmployerEvidence> primary = switch (result.getType()) {
            case EmployerTypeConstants.OUTSOURCING -> outEvidences;
            case EmployerTypeConstants.STAFFING -> staffingEvidences;
            case EmployerTypeConstants.HEADHUNTER -> headhunterEvidences;
            default -> directEvidences;
        };
        result.setPrimaryEvidence(primary.isEmpty() ? null : primary.get(0));

        if (parsed != null) {
            result.setRecruiterName(parsed.getRecruiterName());
            result.setRecruiterTitle(parsed.getRecruiterTitle());
            result.setFinancingStage(parsed.getFinancingStage());
        }
        return result;
    }
}
