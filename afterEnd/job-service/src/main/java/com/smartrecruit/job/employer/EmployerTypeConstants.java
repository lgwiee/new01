package com.smartrecruit.job.employer;

import java.util.List;
import java.util.regex.Pattern;

/**
 * T19 / P1「招聘方身份识别」的全部常量。
 *
 * <p><b>为什么单独建常量类：</b>需求书要求"判定依据（规则，可解释）"，
 * 且答辩时一定会被问"你凭什么说这是猎头/外包"。把关键词清单、外包商名单、
 * 匿名公司名模式集中在这里，被问到时可以直接翻到这一页 —— 而不是散落在
 * 分类器的 if 里变成魔法值。
 *
 * <p><b>关于这些关键词的来源（诚实口径）：</b>全部来自对库内 249 条在招岗位
 * 的<b>实际观察</b>（行业：人工智能；招聘者：伊女士；职位：猎头顾问 这类原文），
 * 加上少量业界公认的外包服务商名号；<b>不是从任何模型或外部数据源学出来的</b>。
 * 因此它必然<b>覆盖不全</b> —— 清单外的外包商会被判成 DIRECT。
 * 这是已知局限，会在覆盖率报告里如实写出，不假装全覆盖。
 */
public final class EmployerTypeConstants {

    private EmployerTypeConstants() {
    }

    // ======================= 身份取值与中文标签 =======================

    /** 企业直招：招聘者是该企业自己的员工（HR / 技术负责人 / 管理层）。 */
    public static final String DIRECT = "DIRECT";
    /** 猎头代招：招聘方是猎头，岗位来自第三方公司。 */
    public static final String HEADHUNTER = "HEADHUNTER";
    /** 人力 / 人才服务：招聘方本身就是人力资源服务机构。 */
    public static final String STAFFING = "STAFFING";
    /** 外包 / 驻场：岗位是外包或驻场派遣性质。 */
    public static final String OUTSOURCING = "OUTSOURCING";
    /** 未识别：以上规则都不命中。 */
    public static final String UNKNOWN = "UNKNOWN";

    public static final String DIRECT_LABEL = "企业直招";
    public static final String HEADHUNTER_LABEL = "猎头代招";
    public static final String STAFFING_LABEL = "人力服务";
    public static final String OUTSOURCING_LABEL = "外包驻场";
    public static final String UNKNOWN_LABEL = "未识别";

    /**
     * 对外（filter-options / 前端筛选标签）暴露的顺序。
     *
     * <p>刻意<b>不含 UNKNOWN</b>：它表示"我们没认出来"，是一个数据缺口而不是
     * 一个可选项，把它做成筛选标签等于让用户去筛"我们不知道的东西"。
     */
    public static final List<String> FILTER_LABELS = List.of(
            DIRECT_LABEL, HEADHUNTER_LABEL, STAFFING_LABEL, OUTSOURCING_LABEL
    );

    /** 按标签取回枚举值；传 null 或认不出时返回 {@link #UNKNOWN}。前端回传的是中文标签。 */
    public static String fromLabel(String label) {
        if (DIRECT_LABEL.equals(label)) {
            return DIRECT;
        }
        if (HEADHUNTER_LABEL.equals(label)) {
            return HEADHUNTER;
        }
        if (STAFFING_LABEL.equals(label)) {
            return STAFFING;
        }
        if (OUTSOURCING_LABEL.equals(label)) {
            return OUTSOURCING;
        }
        return UNKNOWN;
    }

    /** 按枚举值取中文标签；认不出返回 {@link #UNKNOWN_LABEL}。 */
    public static String labelOf(String type) {
        if (DIRECT.equals(type)) {
            return DIRECT_LABEL;
        }
        if (HEADHUNTER.equals(type)) {
            return HEADHUNTER_LABEL;
        }
        if (STAFFING.equals(type)) {
            return STAFFING_LABEL;
        }
        if (OUTSOURCING.equals(type)) {
            return OUTSOURCING_LABEL;
        }
        return UNKNOWN_LABEL;
    }

    // ======================= 判定关键词 =======================

    /**
     * 外包 / 驻场 / 派遣信号词，扫标题与描述。
     *
     * <p>为什么把"派遣"也算外包：对求职者而言，劳动关系在第三方、实际在甲方干活，
     * 与外包是同一类风险，合并展示比细分更诚实（我们也没有数据能区分二者）。
     */
    public static final List<String> OUTSOURCING_KEYWORDS = List.of("外包", "驻场", "派遣");

    /**
     * 人力资源服务机构信号词，扫 {@code job.company_name}。
     *
     * <p>"猎头"也在里面：一家公司名字里带"猎头"（如 XX 猎头公司），
     * 它本身就是服务机构，按人力服务归类，而不是按"代招某一岗位"归类。
     */
    public static final List<String> STAFFING_COMPANY_KEYWORDS =
            List.of("人力资源", "人力", "人才", "劳务", "猎头");

    /**
     * 已知外包服务商名单（匹配 {@code company_name} 的<b>子串</b>）。
     *
     * <p>来源：需求书直接点名的 7 家（中软国际 / 软通动力 / 武汉佰钧成 / 外企德科 /
     * 恩士迅 / 博彦 / 文思海辉）。<b>刻意不再自行扩充</b> —— 每加一个名字都可能
     * 误伤正常企业（比如"中软"开头的非外包公司），新增前必须先在库里核过实例。
     *
     * <p>局限：清单外的外包商不会被识别，会落到 DIRECT。这是保守取向 ——
     * 宁可漏标，不可错标；错标会冤枉一家真实企业。
     */
    public static final List<String> KNOWN_OUTSOURCING_VENDORS = List.of(
            "中软国际", "软通动力", "武汉佰钧成", "外企德科", "恩士迅", "博彦", "文思海辉"
    );

    /** 猎头信号词，扫描述里解析出的「招聘者职位」。 */
    public static final List<String> HEADHUNTER_TITLE_KEYWORDS = List.of("猎头");

    /** BOSS 上的行业枚举里，人力资源服务的取值。 */
    public static final String STAFFING_INDUSTRY = "人力资源服务";

    /**
     * 匿名化公司名模式。
     *
     * <p>两段各兜一类真实样例：
     * <ul>
     *   <li>{@code 某…公司} —— 北京某中型人工智能公司、某大型智能硬件公司</li>
     *   <li>{@code 某(大型|中型|小型)} —— 兜住"某大型半导体芯片上市公司"里中间隔了很多字、
     *       结尾未必是"公司"的情况（实测有"…上市公司"这类后缀）</li>
     * </ul>
     *
     * <p>中间用 {@code [^，,；;。]{0,15}} 而不是 {@code .*} 是<b>防止跨段误吞</b>：
     * 描述里"某"字出现频率不低，无界匹配会把一整串无关文本都算进命中范围。
     *
     * <p><b>匿名化不等于虚假</b>：BOSS 对部分岗位（尤其猎头代招）会隐藏真实公司名，
     * 这是平台的展示策略，不能直接推成"这家公司有问题"。所以它在可信度里
     * 只作为一条高风险信号参与，且必须与其他信号一起看。
     */
    public static final Pattern ANON_COMPANY_PATTERN =
            Pattern.compile("某[^，,；;。]{0,15}公司|某(?:大型|中型|小型)");

    // ======================= 证据规则码 =======================

    /** 规则码：标题含外包/驻场/派遣 */
    public static final String RULE_OUTSOURCING_TITLE = "OUTSOURCING_TITLE";
    /** 规则码：描述含外包/驻场/派遣 */
    public static final String RULE_OUTSOURCING_DESC = "OUTSOURCING_DESC";
    /** 规则码：公司名属于已知外包服务商清单 */
    public static final String RULE_OUTSOURCING_VENDOR = "OUTSOURCING_VENDOR";
    /** 规则码：行业为人力资源服务 */
    public static final String RULE_STAFFING_INDUSTRY = "STAFFING_INDUSTRY";
    /** 规则码：公司名含人力/人才/劳务/猎头 */
    public static final String RULE_STAFFING_COMPANY = "STAFFING_COMPANY";
    /** 规则码：招聘者职位含"猎头" */
    public static final String RULE_HEADHUNTER_TITLE = "HEADHUNTER_TITLE";
    /** 规则码：公司名为匿名化名称 */
    public static final String RULE_HEADHUNTER_ANON = "HEADHUNTER_ANON_COMPANY";
    /** 规则码：招聘者职位是企业内职务，且不含任何人力/猎头/外包信号 */
    public static final String RULE_DIRECT_TITLE = "DIRECT_RECRUITER_TITLE";
    /** 规则码：描述里解析不出招聘者职位，无法归类 */
    public static final String RULE_UNKNOWN_NO_TITLE = "UNKNOWN_NO_RECRUITER_TITLE";
}
