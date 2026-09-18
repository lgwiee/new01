package com.smartrecruit.job.company;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * T29 工商主体核验的全部常量。
 *
 * <p>与 T19 的 {@code EmployerTypeConstants} / {@code CredibilityConstants} 同样的写法：
 * 档位、关键词、结论码全部集中在这里，不散落成 if 里的魔法值 ——
 * 答辩被问"你凭什么说这家是派遣公司"时能直接翻到这一页。
 */
public final class CompanyVerifyConstants {

    private CompanyVerifyConstants() {
    }

    // ======================= 结论码 =======================

    /** 未核验：没有缓存记录，且用户还没点过"用天眼AI核验"。零成本状态。 */
    public static final String STATUS_UNCHECKED = "UNCHECKED";
    /** 已核验：锚定到唯一主体，且登记状态正常（存续/在业）。 */
    public static final String STATUS_VERIFIED = "VERIFIED";
    /** 查无此企业：锚定返回 0 条。<b>不是</b>"我们没查成"。 */
    public static final String STATUS_NOT_FOUND = "NOT_FOUND";
    /** 企业状态异常：登记状态属于注销/吊销/清算/停业。 */
    public static final String STATUS_ABNORMAL = "ABNORMAL";
    /** 含劳务派遣 / 职业中介牌照（本次要回答的核心问题）。 */
    public static final String STATUS_STAFFING = "STAFFING";
    /** 无法核验：无凭证 / 超时 / 限流 / 匿名公司名。绝不扣分。 */
    public static final String STATUS_UNKNOWN = "UNKNOWN";

    public static final String LABEL_UNCHECKED = "未核验";
    public static final String LABEL_VERIFIED = "已核验";
    public static final String LABEL_NOT_FOUND = "查无此企业";
    public static final String LABEL_ABNORMAL = "企业状态异常";
    public static final String LABEL_STAFFING = "含劳务派遣牌照";
    public static final String LABEL_UNKNOWN = "无法核验";

    /** 按结论码取中文标签。 */
    public static String labelOf(String status) {
        if (status == null) {
            return LABEL_UNCHECKED;
        }
        switch (status) {
            case STATUS_VERIFIED:
                return LABEL_VERIFIED;
            case STATUS_NOT_FOUND:
                return LABEL_NOT_FOUND;
            case STATUS_ABNORMAL:
                return LABEL_ABNORMAL;
            case STATUS_STAFFING:
                return LABEL_STAFFING;
            case STATUS_UNKNOWN:
                return LABEL_UNKNOWN;
            default:
                return LABEL_UNCHECKED;
        }
    }

    // ======================= 登记状态 =======================

    /** 视为"正常在营"的登记状态。 */
    public static final List<String> NORMAL_REG_STATUSES = List.of("存续", "在业", "开业", "正常");

    /**
     * 视为"异常"的登记状态。<b>只放硬异常词</b>，不放"迁出""经营异常"这类
     * 需要额外语境的 —— 后者可能是地址变更导致的，直接判"异常"会冤枉企业。
     */
    public static final List<String> ABNORMAL_REG_STATUSES = List.of("注销", "吊销", "清算", "停业", "撤销");

    /** 判定该登记状态属于哪一类：NORMAL / ABNORMAL / OTHER。 */
    public static String regStatusKind(String regStatus) {
        if (regStatus == null || regStatus.isBlank()) {
            return "OTHER";
        }
        String value = regStatus.trim();
        for (String normal : NORMAL_REG_STATUSES) {
            if (value.contains(normal)) {
                return "NORMAL";
            }
        }
        for (String abnormal : ABNORMAL_REG_STATUSES) {
            if (value.contains(abnormal)) {
                return "ABNORMAL";
            }
        }
        return "OTHER";
    }

    // ======================= 劳务派遣 / 职业中介牌照 =======================

    /**
     * 牌照关键词。命中即判"人力 / 派遣公司"。
     *
     * <p>为什么用经营范围而不是公司名：T19 靠 {@code company_name} 含"人力/人才/劳务/猎头"
     * 来猜，名字不带这些字的人力公司一律漏掉。经营范围是工商登记事项，
     * <b>开展这两项业务必须持牌、必须在许可项目里写明</b>，是硬证据。
     */
    public static final List<String> STAFFING_LICENSE_KEYWORDS = List.of("职业中介活动", "劳务派遣服务");

    /**
     * "不含…"的否定括号。
     *
     * <p><b>这是实测踩到的坑，必须处理：</b>慧博云通的经营范围里，
     * 「一般项目」写着 {@code 人力资源服务（不含职业中介活动、劳务派遣服务）}，
     * 「许可项目」才写着 {@code 职业中介活动；劳务派遣服务}。
     * 直接 {@code contains} 匹配的话，一家<b>只有一般项目、确实不含牌照</b>的公司
     * 也会命中 —— 因为它们通常也会写这句"不含"的括注。
     * 所以先剔掉否定括号，再匹配。见 {@link #staffingLicenseTerms}。
     */
    private static final Pattern NEGATED_PARENTHETICAL = Pattern.compile("[（(]不含[^）)]{0,80}[）)]");

    /**
     * 从经营范围里判定是否持有劳务派遣 / 职业中介牌照。
     *
     * @param businessScope 工商登记的经营范围原文
     * @return 命中的关键词列表；空列表表示未持有（或被"不含"否定）
     */
    public static List<String> staffingLicenseTerms(String businessScope) {
        List<String> hits = new ArrayList<>();
        if (businessScope == null || businessScope.isBlank()) {
            return hits;
        }
        // 第一步：剔除"（不含职业中介活动、劳务派遣服务）"这类否定括注。
        // 换成分号而不是空串，是为了不把前后两个词粘成一个不存在的词。
        String cleaned = NEGATED_PARENTHETICAL.matcher(businessScope).replaceAll("；");
        for (String keyword : STAFFING_LICENSE_KEYWORDS) {
            if (cleaned.contains(keyword)) {
                hits.add(keyword);
            }
        }
        return hits;
    }

    /**
     * 给牌照命中结论取一段可复核的证据。
     *
     * <p>优先截「许可项目」开始的片段 —— 那才是登记机关核准的持牌范围，
     * 也就是我们判定的直接依据。找不到时退回关键词周边文本。
     */
    public static String licenseEvidence(String businessScope, String firstKeyword) {
        if (businessScope == null) {
            return "";
        }
        int licenseAt = businessScope.indexOf("许可项目");
        if (licenseAt >= 0) {
            return excerpt(businessScope, licenseAt, EVIDENCE_MAX_LENGTH);
        }
        int keywordAt = firstKeyword == null ? -1 : businessScope.indexOf(firstKeyword);
        if (keywordAt >= 0) {
            int from = Math.max(0, keywordAt - EVIDENCE_RADIUS);
            return excerpt(businessScope, from, EVIDENCE_MAX_LENGTH);
        }
        return excerpt(businessScope, 0, EVIDENCE_MAX_LENGTH);
    }

    /** 证据片段最大字符数。够看清一整个「许可项目」段，又不至于把整段经营范围搬进库。 */
    public static final int EVIDENCE_MAX_LENGTH = 300;

    /** 关键词周边取证的半径。 */
    public static final int EVIDENCE_RADIUS = 60;

    /** 从 {@code from} 开始截取，超长补省略号。 */
    public static String excerpt(String text, int from, int maxLength) {
        if (text == null) {
            return "";
        }
        int start = Math.max(0, Math.min(from, text.length()));
        int end = Math.min(text.length(), start + maxLength);
        String body = text.substring(start, end);
        return end < text.length() ? body + "…" : body;
    }

    // ======================= 入库前截断宽度 =======================

    /** 与建表 DDL 的列宽一一对应。宁可入库前截断，也不要在 insert 时炸掉整次核验。 */
    public static final int COL_COMPANY_NAME = 80;
    public static final int COL_MATCHED_NAME = 120;
    public static final int COL_CREDIT_CODE = 32;
    public static final int COL_REG_STATUS = 20;
    public static final int COL_STAFF_NUM_RANGE = 30;
    public static final int COL_BUSINESS_SCOPE = 500;
    public static final int COL_LEGAL_PERSON = 40;
    public static final int COL_ESTABLISHED_AT = 20;
    public static final int COL_REG_CAPITAL = 40;
    public static final int COL_STATUS = 20;
    public static final int COL_SOURCE = 20;
    public static final int COL_MATCH_REASON = 255;
    public static final int COL_STAFFING_TERMS = 120;
    public static final int COL_NOTE = 255;
    public static final int COL_RAW_EXCERPT = 500;

    /** 按列宽截断（null 安全）。 */
    public static String fit(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    // ======================= 约束 =======================

    /**
     * 单次批量核验上限 10 家。
     *
     * <p>为什么设上限而不是"能查多少查多少"：一次批量就是 2×N 次 CLI 调用，
     * 全是用户的额度。10 家 = 最多 20 次调用，是一个点下去之前能想清楚的数量。
     * 超过直接 400，不做静默截断 —— 静默截断会让用户以为 30 家都查过了。
     */
    public static final int MAX_BATCH = 10;

    /** 单家公司的最大 CLI 调用次数：锚定 1 次 + 登记 1 次。有缓存则 0 次。 */
    public static final int MAX_CALLS_PER_COMPANY = 2;

    /** CLI 超时（秒）。冷启动慢，20 秒是实测留够的余量。 */
    public static final int DEFAULT_TIMEOUT_SECONDS = 20;

    /** 缓存数据来源标识。 */
    public static final String SOURCE_TYC_CLI = "tyc-cli";

    /**
     * 结论由本地规则得出、未调用任何外部工具（目前只有"匿名公司名不可核验"这一种）。
     *
     * <p>与 {@link #SOURCE_TYC_CLI} 区分开，是为了让缓存表自己说清楚
     * <b>哪一条是花额度换来的、哪一条是白捡的</b>。
     */
    public static final String SOURCE_LOCAL_RULE = "local-rule";

    /** 匿名名 / 未知名的结论说明（约束 4：不调 CLI，省额度）。 */
    public static final String NOTE_ANONYMOUS =
            "公司名为匿名化写法（如「某…公司」），工商库没有可锚定的主体，不消耗额度去查。";

    /** 无凭证 / 未启用时的说明（约束 6：优雅降级）。 */
    public static final String NOTE_NO_CREDENTIAL =
            "未启用或未登录天眼AI，无法核验。本次不产生任何分数变化。";

    // ======================= 官方公示系统（零成本那一路） =======================

    /** 国家企业信用信息公示系统检索地址，预填公司名。零成本，优先给用户这条路。 */
    public static final String GSXT_SEARCH_URL = "https://www.gsxt.gov.cn/index.html?keyword=";

    /**
     * 前端在"去官方公示系统核验"旁边要展示的检查清单。
     *
     * <p>给链接不够 —— 用户打开公示系统后不知道该看什么。把要看哪四项写清楚，
     * 人工核验才有可操作性。
     */
    public static final List<String> GSXT_CHECKLIST = List.of(
            "登记状态是否为「存续 / 在业」（注销、吊销即异常）",
            "经营范围是否含「职业中介活动」或「劳务派遣服务」（含则可能为人力/派遣公司）",
            "注册资本与企业宣称的规模是否相称",
            "成立时间与在招岗位数量是否匹配"
    );

    /** 额度消耗说明文案，供前端展示（约束：不能用户不知情就烧额度）。 */
    public static final String QUOTA_NOTE =
            "本功能在点击时调用天眼AI（tyc CLI）实时查询工商登记信息，会消耗该账号的调用额度；"
                    + "同一家公司只查一次，结果永久缓存，重复查看不再消耗。"
                    + "「去官方公示系统核验」不消耗任何额度。";
}
