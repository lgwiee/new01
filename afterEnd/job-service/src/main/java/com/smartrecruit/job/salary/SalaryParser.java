package com.smartrecruit.job.salary;

import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T149：把平台返回的薪资<b>原文</b>解析成 {@code (minK, maxK, interval)} 三列。
 *
 * <h3>为什么放在 job-service，而不是 common</h3>
 * <ul>
 *   <li><b>写入方只有它</b>：{@code job.salary_*} 三个列的写入点全部在 job-service
 *       （{@code JobIngestServiceImpl} 采集入库、{@code JobSubmitServiceImpl} 用户投稿、
 *       回填脚本）；</li>
 *   <li><b>读取方只有它</b>：五档筛选的 SQL 也在 job-service 的 {@code JobMapper.xml}；</li>
 *   <li>common 模块放的是<b>跨服务</b>的东西（鉴权过滤器、统一响应）。
 *       把一个只有 job-service 懂语义的解析器放进去，等于给它发了一张"谁都能用"的通行证 ——
 *       match-service 已经有自己的薪资差距口径（{@code SalaryGapView}），
 *       两边共用一个解析器反而会掩盖口径差异。</li>
 * </ul>
 *
 * <h3>单位口径（与 t149_salary_struct.sql / t160_salary_scale3.sql 的列注释逐字对应）</h3>
 * 数值一律是 <b>K（千元）</b>，时间基由 {@link Salary#interval()} 给出：
 * <pre>
 *   monthly  15-30K → 15 / 30        1-1.5万 → 10 / 15        8000-12000元 → 8 / 12
 *   daily    200-300元/天 → 0.200 / 0.300
 *   hourly   50-80元/时   → 0.050 / 0.080      15.5元/时 → 0.016（四舍五入到 3 位）
 *   yearly   年薪20-40万   → 200 / 400
 * </pre>
 *
 * <h3>T160：精度从 2 位小数提到 3 位（列 DECIMAL(12,3)）</h3>
 * 2 位装不下小额时薪：{@code 15.5元/时} = 0.0155 → 四舍五入到 0.02，误差 <b>29%</b>；
 * 3 位得 0.016，误差 3.2%。<b>3 位仍是四舍五入</b>（{@code 25元/时} = 0.025 正好落在 3 位上，
 * 旧口径被存成 0.03，误差 20%）。要彻底无误差需要 4 位，那会把"每月几天/每天几小时"
 * 之外的假设又引进来一遍，本单按工单拍板的 3 位落地。
 * <b>日/时/年一律不折算</b>：折成月薪要假设"每月按几天 / 一天按几小时 / 一年按几个月"，
 * 一旦哪天改成 21.75 天，历史数据全部要重算，而且没人能证明当初用的是哪个乘数。
 * 查询侧要用等价值时自己在 SQL 里乘，乘数看得见、可追溯。
 *
 * <h3>为什么不是"一个正则搞定"</h3>
 * 四种写法各有一套单位与时间基，混在一起的正则必然出现判定顺序问题 —— 例如
 * {@code 150-200元/天} 若先命中 {@code 元} 就会被 ÷1000 当成 0.2K/月，
 * 落进"5K以下"这一档。这里改成四步固定顺序（去装饰 → 定时间基 → 定单位 → 取数），
 * 每一步只做一个判断，顺序写在 {@link #analyze} 的注释里。
 *
 * <p><b>不抛异常</b>：解析是入库链路的旁路，任何异常都不该让一条好岗位入库失败。
 * 解析不出来就返回 {@link Status#FAILED}，调用方写 NULL 并计数。
 */
@Slf4j
public final class SalaryParser {

    private SalaryParser() {
    }

    /** 时间基。列里存的是 {@link #code()}（小写单词），不是枚举名。 */
    public enum Interval {
        MONTHLY("monthly"),
        DAILY("daily"),
        HOURLY("hourly"),
        YEARLY("yearly");

        private final String code;

        Interval(String code) {
            this.code = code;
        }

        /** 落库值（{@code salary_interval} 列的取值）。 */
        public String code() {
            return code;
        }
    }

    /** 解析结果。{@code minK} / {@code maxK} 单位见类注释，{@code interval} 非空。 */
    public record Salary(BigDecimal minK, BigDecimal maxK, Interval interval) {
    }

    /** 解析状态。{@code NEGOTIABLE} 与 {@code FAILED} 都写 NULL，但含义与打点方式不同。 */
    public enum Status {
        /** 解析成功，三列都有值。 */
        PARSED,
        /** 面议 / 空串 —— 平台就是没给数字，<b>不是问题</b>，不计失败。 */
        NEGOTIABLE,
        /** 有数字但解析不出（如 {@code 15-面议}、区间倒挂、非正数）—— 需要打点排查。 */
        FAILED
    }

    /** {@code analyze} 的返回：状态 + 值（非 PARSED 时 value 为 null）。 */
    public record Result(Status status, Salary value) {
        private static final Result NEGOTIABLE = new Result(Status.NEGOTIABLE, null);
        private static final Result FAILED = new Result(Status.FAILED, null);
    }

    /**
     * 装饰尾巴：{@code ·14薪} / {@code ·13薪} / {@code 14薪} 这类"发几个月"的信息。
     *
     * <p>必须先去干净再取数字，否则 {@code 15-30K·14薪} 里那个 14 会被当成"上限"。
     * 前面允许一个分隔符（{@code ·} / 空格 / 全角间隔号），因为两种写法库里都有。
     */
    private static final Pattern PAY_MONTHS = Pattern.compile("[·•・\\s]*\\d+\\s*薪");

    /** 数字：整数或小数。不用 {@code \d+\.?\d*} 是因为"1."这种尾部点会解析失败。 */
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?");

    /** 全角数字 → 半角。库里目前没有，但采集端不保证，转换成本低于一次线上排错。 */
    private static final char[] FULLWIDTH_DIGITS = "０１２３４５６７８９".toCharArray();

    /**
     * 解析主入口（便利方法）：只要值，不要状态。
     *
     * <p>入库链路用它 —— 三列直接取 {@code null} 就是"写 NULL"。
     * 需要区分"面议"与"解析失败"以便打点的调用方（回填脚本、入库统计）用 {@link #analyze}。
     */
    public static Salary parse(String raw) {
        return analyze(raw).value();
    }

    /**
     * 解析并给出状态。
     *
     * <p>四步固定顺序，<b>不可调换</b>：
     * <ol>
     *   <li><b>去装饰</b>：剥掉 {@code ·14薪}，否则 14 会混进数字序列；</li>
     *   <li><b>定时间基</b>：看 {@code /天 /时 /年} 与 {@code 年薪}。必须早于定单位 ——
     *       {@code 元/天} 也含 {@code 元}，晚一步就会被 ÷1000 当成年薪的千元值；</li>
     *   <li><b>定单位</b>：{@code 万} ×10 → {@code 元} ÷1000 → 其余（K/k/裸数字）×1。
     *       {@code 万} 必须在 {@code 元} 之前：{@code 1.2万元} 若先命中 元 会算成 0.0012K；</li>
     *   <li><b>取数</b>：第一个数是下限、第二个是上限；只有一个数时上下限相同。
     *       一个数都没有 → 面议。</li>
     * </ol>
     */
    public static Result analyze(String raw) {
        if (raw == null || raw.isBlank()) {
            return Result.NEGOTIABLE;
        }
        String s = normalize(raw);
        if (s.isEmpty()) {
            return Result.NEGOTIABLE;
        }

        // 1) 去装饰
        s = PAY_MONTHS.matcher(s).replaceAll("");

        // 2) 先看有没有数字 —— 没有就是面议（"面议" / "薪资面议" / "详谈"），
        //    这一步必须在定单位之前，否则"面议"会被当成"无单位 → ×1"然后失败。
        Matcher m = NUMBER.matcher(s);
        if (!m.find()) {
            return Result.NEGOTIABLE;
        }

        // 3) 定时间基
        Interval interval = detectInterval(s);

        // 4) 定单位
        BigDecimal factor;
        if (s.contains("万")) {
            factor = BigDecimal.TEN;                       // 1万 = 10K
        } else if (s.contains("元")) {
            factor = new BigDecimal("0.001");              // 1元 = 0.001K
        } else {
            factor = BigDecimal.ONE;                       // K / k / 裸数字
        }

        // 5) 取数（m 已定位在第一个数字上，用 reset 重新从头扫，避免漏掉第一个）
        m.reset();
        BigDecimal first = null;
        BigDecimal second = null;
        while (m.find()) {
            BigDecimal v = new BigDecimal(m.group());
            if (first == null) {
                first = v;
            } else {
                second = v;
                break;
            }
        }
        BigDecimal min = first;
        BigDecimal max = (second == null) ? first : second;

        // 6) 合理性：非正数、区间倒挂都算解析失败（写 NULL 比写脏值安全 ——
        //    写进去就会被"5K以下"这档当真的捞出来）。
        if (min.signum() <= 0 || max.signum() <= 0) {
            log.debug("[SALARY] 非正数，判为解析失败: raw={}", raw);
            return Result.FAILED;
        }
        if (min.compareTo(max) > 0) {
            log.debug("[SALARY] 区间倒挂，判为解析失败: raw={} min={} max={}", raw, min, max);
            return Result.FAILED;
        }

        BigDecimal minK = scale(min.multiply(factor));
        BigDecimal maxK = scale(max.multiply(factor));
        return new Result(Status.PARSED, new Salary(minK, maxK, interval));
    }

    /**
     * 时间基判定（顺序：时 → 天 → 年 → 默认月）。
     *
     * <p>{@code /时} 必须在 {@code /天} 之前判断吗？两者互不包含，顺序无所谓；
     * 但 {@code 小时} 含 {@code 时}，所以要判 {@code 时} 而不是 {@code 小时} 才能覆盖
     * {@code 元/小时} 这种写法。
     */
    private static Interval detectInterval(String s) {
        if (s.contains("/时") || s.contains("每小时")) {
            return Interval.HOURLY;
        }
        if (s.contains("/天") || s.contains("/日")) {
            return Interval.DAILY;
        }
        if (s.contains("年薪") || s.contains("/年")) {
            return Interval.YEARLY;
        }
        return Interval.MONTHLY;
    }

    /** 全角数字转半角 + 去首尾空白。 */
    private static String normalize(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            int idx = -1;
            for (int d = 0; d < FULLWIDTH_DIGITS.length; d++) {
                if (c == FULLWIDTH_DIGITS[d]) {
                    idx = d;
                    break;
                }
            }
            sb.append(idx >= 0 ? (char) ('0' + idx) : c);
        }
        return sb.toString().trim();
    }

    /**
     * 统一三位小数（列是 DECIMAL(12,3)，见 t160_salary_scale3.sql）。
     *
     * <p><b>为什么在 Java 侧就定死 3 位，而不是"给 4 位让 MySQL 自己截"</b>：
     * 那样 Java 拿到的 0.0155 与库里存的 0.016 不是同一个数 —— 写日志、写缓存、
     * 写响应时看到的值与再查一次库得到的不一样，是排查时最难缠的一类差异。
     * 这里先把值收敛到列的精度，Java 侧与库侧永远一致。
     *
     * <p>四舍五入而不是直接截断：{@code 0.0155 → 0.015} 会让小额时薪系统性偏低，
     * 而 HALF_UP 只影响第三位，误差上下对称。
     */
    private static BigDecimal scale(BigDecimal value) {
        return value.setScale(3, RoundingMode.HALF_UP);
    }
}
