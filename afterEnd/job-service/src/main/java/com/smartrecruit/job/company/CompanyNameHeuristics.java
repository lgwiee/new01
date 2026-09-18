package com.smartrecruit.job.company;

import com.smartrecruit.job.employer.EmployerTypeConstants;

import java.util.regex.Pattern;

/**
 * 公司名的本地启发式判断：能不能核验、锚定到哪一条。
 *
 * <p><b>为什么单独一个类：</b>这些判断是"零成本那一路"（混合方案的第①层）的核心。
 * 库里 21 条形如「北京某中型人工智能公司」的岗位，工商库<b>必然</b>查不到 ——
 * 与其花额度去问一次天眼AI 换回"空"，不如在本地就判"名称不可核验"。
 * 规则与外部核验的结论一致，但成本是 0。
 *
 * <p>刻意复用 T19 的 {@link EmployerTypeConstants#ANON_COMPANY_PATTERN}，
 * 而不是另写一套匿名正则：两处对"什么算匿名公司名"的判断必须一致，
 * 否则会出现"可信度说这是匿名岗位，核验模块却拿它去查工商库"的自相矛盾。
 */
public final class CompanyNameHeuristics {

    private CompanyNameHeuristics() {
    }

    /** 常见的企业名后缀，用于剥离后做前缀比较。按长度倒序，先剥长的。 */
    private static final String[] COMPANY_SUFFIXES = {
            "股份有限责任公司", "有限责任公司", "股份有限公司", "有限公司",
            "股份公司", "集团有限公司", "集团", "公司", "厂", "店", "中心", "事务所"
    };

    /** 城市/行政区前缀，用于剥离后比较核心字号。 */
    private static final Pattern CITY_PREFIX = Pattern.compile(
            "^(北京|上海|天津|重庆|广州|深圳|杭州|南京|苏州|成都|武汉|西安|长沙|郑州|青岛|宁波|厦门|合肥|济南|福州|大连|沈阳|哈尔滨|昆明|贵阳|南宁|石家庄|太原|南昌|兰州|乌鲁木齐|呼和浩特|银川|西宁|海口|拉萨|无锡|佛山|东莞|珠海|中山|温州|嘉兴|绍兴|台州|金华|泉州|南通|徐州|常州|烟台|潍坊|洛阳|惠州|香港|澳门|台湾)"
                    + "(市|省|特别行政区)?");

    /**
     * 这个公司名能不能拿去工商核验。
     *
     * <p>返回 false 的两种情况：① 命中 T19 的匿名化模式；
     * ② 名字里带占位符（XX / 某某 / *** / 未知 / 保密）。
     * 两种都不调 CLI —— 查了也是空，纯烧额度。
     */
    public static boolean isVerifiable(String companyName) {
        if (companyName == null || companyName.isBlank()) {
            return false;
        }
        String name = companyName.trim();
        if (EmployerTypeConstants.ANON_COMPANY_PATTERN.matcher(name).find()) {
            return false;
        }
        // 占位符类：X 公司、XX科技、某某公司、待定、保密
        if (name.contains("XX") || name.contains("xx") || name.contains("某某")
                || name.contains("***") || name.contains("待定") || name.contains("保密")) {
            return false;
        }
        // 全是非中文非字母（例如「——」「个人」这类），没见过这样的公司名
        return name.length() >= 3;
    }

    /**
     * 剥离企业名后缀，取"字号"。用于判断库内简称与工商全名是不是同一家。
     *
     * <p>例：「慧博云通」→「慧博云通」；「慧博云通科技股份有限公司」→「慧博云通科技」。
     */
    public static String coreName(String name) {
        if (name == null) {
            return "";
        }
        String value = name.trim();
        for (String suffix : COMPANY_SUFFIXES) {
            if (value.length() > suffix.length() && value.endsWith(suffix)) {
                return value.substring(0, value.length() - suffix.length());
            }
        }
        return value;
    }

    /** 去掉城市前缀后的名字，用于跨城市比较核心字号。 */
    public static String withoutCityPrefix(String name) {
        if (name == null) {
            return "";
        }
        return CITY_PREFIX.matcher(name.trim()).replaceFirst("");
    }

    /**
     * 库内名与工商全名是否"看起来是同一家"。
     *
     * <p>判定用<b>互相包含</b>：任一方含另一方就算匹配。
     * 例：「慧博云通」⊂「慧博云通科技股份有限公司」→ 同一家；
     * 库内「长沙奇亚籽科技」vs 工商「长沙奇亚籽网络科技有限公司」→
     * 去后缀后「长沙奇亚籽科技」与「长沙奇亚籽网络科技」，前者不包含后者、
     * 后者也不包含前者，但<b>都含同一个字号前缀「长沙奇亚籽」</b>。
     *
     * <p>所以再加一条：宽容匹配（coreName 前缀 ≥3 字相同）。仍然不合才判 MISMATCH。
     * 宁可漏判 name_mismatch，也不要把同一家的简称说成"名称不符"——
     * 后者会让用户误以为公司在冒名。
     */
    public static boolean looksLikeSameCompany(String libraryName, String registryName) {
        if (libraryName == null || registryName == null) {
            return false;
        }
        String lib = libraryName.trim();
        String reg = registryName.trim();
        if (lib.isEmpty() || reg.isEmpty()) {
            return false;
        }
        if (reg.contains(lib) || lib.contains(reg)) {
            return true;
        }
        return commonPrefixLength(coreName(withoutCityPrefix(lib)), coreName(withoutCityPrefix(reg))) >= 3;
    }

    /** 两个字符串的公共前缀长度。 */
    static int commonPrefixLength(String a, String b) {
        int max = Math.min(a.length(), b.length());
        int i = 0;
        while (i < max && a.charAt(i) == b.charAt(i)) {
            i++;
        }
        return i;
    }
}
