package com.smartrecruit.job.credibility;

import com.smartrecruit.job.employer.EmployerTypeClassifier;
import com.smartrecruit.job.employer.EmployerTypeResult;
import com.smartrecruit.job.util.FreshnessUtils;
import com.smartrecruit.job.util.JobDescriptionParser;
import com.smartrecruit.job.util.RefreshConstants;
import com.smartrecruit.job.util.RefreshKeywordExtractor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * T23 自检（P0 新鲜度 / P1 刷新 / P3 智联字段兼容）。
 *
 * <p>写法沿用 T16 的 {@code ScoringSelfCheck}：一个 {@code main} 方法跑完所有断言，
 * 输出 PASS/FAIL 计数，<b>不引入测试框架</b>（需求书铁律：不加依赖）。
 *
 * <p>用法：
 * <pre>
 *   mvn -B -pl job-service -am compile
 *   java -cp "job-service/target/classes;common/target/classes;$(cat job-service/target/cp.txt)" \
 *        com.smartrecruit.job.credibility.T23SelfCheck [--break=xxx]
 * </pre>
 *
 * <p>{@code --break} 用来<b>证明断言不是空跑</b>：
 * <ul>
 *   <li>{@code --break=freshness} 故意把档位边界算错，相关断言必须 FAIL</li>
 *   <li>{@code --break=caliber}   故意退回 T43 之前的旧口径（按 updatedAt 算），
 *       反证段的断言必须 FAIL —— 用来证明"非数据写入不影响新鲜度"这条不是空跑</li>
 *   <li>{@code --break=keyword}  故意让抽取器返回编造的关键词，相关断言必须 FAIL</li>
 *   <li>{@code --break=zhilian}  故意用会抛异常的输入，相关断言必须 FAIL</li>
 * </ul>
 */
public class T23SelfCheck {

    private static int pass = 0;
    private static int fail = 0;
    private static String breakMode = null;

    public static void main(String[] args) {
        for (String arg : args) {
            if (arg.startsWith("--break=")) {
                breakMode = arg.substring("--break=".length());
            }
        }

        System.out.println("=== T23 自检（P0 新鲜度 / P1 刷新 / P3 智联兼容）===");
        if (breakMode != null) {
            System.out.println("!! 破坏模式：--break=" + breakMode + "（对应断言必须 FAIL）");
        }
        System.out.println();

        checkFreshness();
        checkKeywordExtractor();
        checkZhilianCompatibility();
        checkRefreshConstants();

        System.out.println("---------------------------------------------");
        System.out.printf("断言：PASS=%d  FAIL=%d%n", pass, fail);
        if (fail > 0) {
            System.out.println("自检失败：" + fail + " 项不符合预期。");
            System.exit(1);
        }
        if (breakMode != null) {
            System.out.println("!! 期望 FAIL，实际全 PASS —— 断言失效了！");
            System.exit(1);
        }
        System.out.println("自检通过。");
    }

    // ==================== P0：新鲜度 ====================

    private static void checkFreshness() {
        section("P0 数据新鲜度：档位边界（口径 = 采集时间 createdAt）");

        LocalDateTime now = LocalDateTime.of(2026, 9, 15, 12, 0, 0);
        int[][] cases = {
                {0, 0}, {1, 1}, {3, 3}, {4, 4}, {7, 7}, {8, 8}, {30, 30}, {31, 31}, {365, 365}
        };
        String[] expected = {
                FreshnessUtils.FRESH, FreshnessUtils.FRESH, FreshnessUtils.FRESH,
                FreshnessUtils.AGING, FreshnessUtils.AGING,
                FreshnessUtils.STALE, FreshnessUtils.STALE,
                FreshnessUtils.VERY_STALE, FreshnessUtils.VERY_STALE
        };

        for (int i = 0; i < cases.length; i++) {
            int days = cases[i][0];
            LocalDateTime time = now.minusDays(days).minusHours(1);
            Integer actual = FreshnessUtils.daysSinceCollected(time, now);
            String level = "freshness".equals(breakMode)
                    ? FreshnessUtils.FRESH  // 破坏：一律说新鲜
                    : FreshnessUtils.levelOf(actual);
            expect("距今 " + days + " 天 -> days=" + days, (Integer) days, actual);
            expect("距今 " + days + " 天 -> 档位 " + expected[i],
                    expected[i] + "(" + FreshnessUtils.labelOf(expected[i]) + ")",
                    level + "(" + FreshnessUtils.labelOf(level) + ")");
        }

        section("P0 数据新鲜度：缺失与未来时间（只看采集时间）");
        // T43：没有"updatedAt 为空退到 createdAt"这回事了 —— 采集时间本身就是唯一口径。
        Integer collected5 = FreshnessUtils.daysSinceCollected(now.minusDays(5), now);
        expect("采集于 5 天前 -> days=5", (Integer) 5, collected5);

        // 采集时间为空 -> null，绝不填 0，也绝不去拿 updatedAt 顶替
        Integer noCollected = FreshnessUtils.daysSinceCollected(null, now);
        expect("采集时间为空 -> null（不填 0、不拿 updatedAt 顶替）", "null", String.valueOf(noCollected));
        expect("采集时间为空 -> 档位 UNKNOWN",
                FreshnessUtils.UNKNOWN, FreshnessUtils.levelOf(noCollected));

        // 未来时间（脏数据）不产生负天数
        Integer future = FreshnessUtils.daysSinceCollected(now.plusDays(2), now);
        expect("数据时间在未来 -> 归零而不是负数", (Integer) 0, future);

        checkFreshnessCaliber(now);
    }

    /**
     * T43 的<b>反证测试</b>：同一条数据，采集时间固定，只把 {@code updatedAt} 换成各种被污染的值，
     * 新鲜度必须一模一样 —— 即"非数据写入不再影响新鲜度"。
     *
     * <p>为什么必须留这一段：S6 回填只改了 industry / company_scale，就因为用的是 updated_at 口径，
     * 把 159 行刷成了"今天刚更新"。这里就是那次事故的回归护栏。
     *
     * <p>{@code --break=caliber} 会退回旧口径（按 updatedAt 算），此时这些断言必须 FAIL
     * —— 否则说明这段反证是空跑的。
     */
    private static void checkFreshnessCaliber(LocalDateTime now) {
        section("P0 数据新鲜度：口径反证（updatedAt 不参与计算）");

        // 采集于 9 天前 -> 9 天 / STALE。这个期望值在下面 5 种 updatedAt 下都不能变。
        LocalDateTime collected = now.minusDays(9);
        String[] names = {
                "updatedAt=null",
                "updatedAt=今天（模拟 S6 回填把 updated_at 刷成当天）",
                "updatedAt=30天前",
                "updatedAt=未来（时钟回拨/脏数据）",
                "updatedAt=采集当天"
        };
        LocalDateTime[] updatedVariants = {
                null, now, now.minusDays(30), now.plusDays(1), collected
        };

        for (int i = 0; i < updatedVariants.length; i++) {
            LocalDateTime updated = updatedVariants[i];
            Integer days = "caliber".equals(breakMode)
                    ? oldCaliberDays(updated, collected, now)   // 破坏：退回 T43 之前的旧口径
                    : FreshnessUtils.daysSince(updated, collected, now);
            String level = FreshnessUtils.levelOf(days);
            expect("反证#" + (i + 1) + " " + names[i] + " -> days 仍为 9", (Integer) 9, days);
            expect("反证#" + (i + 1) + " " + names[i] + " -> 档位仍为 STALE",
                    FreshnessUtils.STALE + "(" + FreshnessUtils.labelOf(FreshnessUtils.STALE) + ")",
                    level + "(" + FreshnessUtils.labelOf(level) + ")");
        }

        // 采集于今天：不管 updatedAt 多旧，都必须是"新鲜"——反过来再证一次。
        Integer freshNow = FreshnessUtils.daysSince(now.minusDays(40), now, now);
        expect("采集于今天 + updatedAt=40天前 -> 仍是 FRESH",
                FreshnessUtils.FRESH, FreshnessUtils.levelOf(freshNow));
    }

    /**
     * <b>仅供 {@code --break=caliber} 使用</b>：T43 之前的旧口径（updatedAt 优先，为空才退 createdAt）。
     * 留着它是为了证明反证段确实能抓到口径回退，不要拿到业务代码里用。
     */
    private static Integer oldCaliberDays(LocalDateTime updatedAt, LocalDateTime createdAt, LocalDateTime now) {
        LocalDateTime base = updatedAt != null ? updatedAt : createdAt;
        if (base == null || now == null) {
            return null;
        }
        return (int) Math.max(0, java.time.Duration.between(base, now).getSeconds() / 86400L);
    }

    // ==================== P1：关键词抽取 ====================

    private static void checkKeywordExtractor() {
        section("P1 刷新：关键词抽取");

        // 期望值说明：命中"更长的已知岗位名"优先于生僻片段。
        // 《机器人slam算法工程师》抽到"算法工程师"而不是"slam算法"是刻意的 ——
        // 拿"slam算法"去平台重搜很可能 0 结果，而"算法工程师"是平台标准检索词。
        String[][] titles = {
                {"机器人slam算法工程师", "算法工程师"},
                {"前端开发工程师（React+Vue - 外包项目）", "前端开发工程师"},
                {"嵌入式软件工程师", "嵌入式软件工程师"},
                {"网络安全员", "网络安全员"},
        };
        for (String[] item : titles) {
            RefreshKeywordExtractor.Keyword kw = RefreshKeywordExtractor.extract(item[0]);
            expect("标题《" + item[0] + "》抽到关键词", item[1], kw.getValue());
        }

        // 抽不出来必须返回 null，不许编造
        String garbage = "!!!???";
        RefreshKeywordExtractor.Keyword none = RefreshKeywordExtractor.extract(garbage);
        String value = "keyword".equals(breakMode) ? "Java" : none.getValue();  // 破坏：编一个
        expect("抽不出关键词 -> value=null", "null", String.valueOf(value));
        expect("抽不出关键词 -> source=NONE",
                RefreshKeywordExtractor.SOURCE_NONE, none.getSource());
        expect("抽不出关键词 -> 有说明文案", true,
                none.getNote() != null && none.getNote().contains("人工指定"));

        // 空标题不抛异常
        expect("空标题不抛异常 -> null", "null",
                String.valueOf(RefreshKeywordExtractor.extract("").getValue()));
        expect("null 标题不抛异常 -> null", "null",
                String.valueOf(RefreshKeywordExtractor.extract(null).getValue()));
    }

    // ==================== P3：智联字段兼容 ====================

    private static void checkZhilianCompatibility() {
        section("P3 智联兼容：description 格式变了也不能抛异常");

        List<String> samples = new ArrayList<>();
        // 智联常见的另一种格式（假设）：换行分隔、英文冒号、字段缺失
        samples.add("职位亮点：五险一金\n技能要求：Java、Spring\n公司地址：北京");
        samples.add("");
        samples.add("这是一段完全没有键值对的自然语言描述，没有任何冒号或分号。");
        samples.add("行业：;规模：；融资阶段：:招聘者：：职位：");   // 键全空
        samples.add("技能：Java、Python、C++；福利：包吃住");       // 没有"职位："键

        for (int i = 0; i < samples.size(); i++) {
            String desc = samples.get(i);
            try {
                if ("zhilian".equals(breakMode) && i == 0) {
                    throw new RuntimeException("故意抛出的异常");
                }
                JobDescriptionParser.ParsedDescription parsed = JobDescriptionParser.parse(desc);
                // 解析不出"职位："，身份应为 UNKNOWN（不猜、不默认 DIRECT）。
                // 公司名必须用**普通名字**：这里一度写成"某公司"，它命中匿名化规则
                // 被判 HEADHUNTER —— 那是分类器的正确行为，却盖住了本条真正要验的点。
                EmployerTypeResult result = EmployerTypeClassifier.classify(
                        "某岗位", "北京示例科技有限公司", null, desc, parsed);
                expect("样例#" + (i + 1) + " 解析不抛异常", true, true);
                expect("样例#" + (i + 1) + " 无职位信息 -> UNKNOWN（不是 DIRECT）",
                        "UNKNOWN", result.getType());
            } catch (Exception e) {
                expect("样例#" + (i + 1) + " 解析不抛异常", true, false);
                System.out.println("     异常：" + e.getMessage());
            }
        }

        // 正常 BOSS 格式仍然解析得出来（回归保护）
        JobDescriptionParser.ParsedDescription boss =
                JobDescriptionParser.parse("行业：人工智能；规模：20-99人；招聘者：吴女士；职位：人事经理；技能：Java");
        expect("BOSS 格式回归：职位=人事经理", "人事经理", boss.getRecruiterTitle());
    }

    // ==================== P1：常量 ====================

    private static void checkRefreshConstants() {
        section("P1 刷新：限流常量");
        expect("单次上限 = 20", 20, RefreshConstants.MAX_BATCH);
        expect("reason 全集含 missing_industry", true,
                RefreshConstants.REASONS.contains("missing_industry"));
        expect("reason 全集含 missing_scale", true,
                RefreshConstants.REASONS.contains("missing_scale"));
        expect("reason 全集含 stale", true,
                RefreshConstants.REASONS.contains("stale"));
        expect("stale 阈值 = 7 天", 7, FreshnessUtils.REFRESH_STALE_DAYS);
    }

    // ==================== 工具 ====================

    private static void section(String title) {
        System.out.println("── " + title);
    }

    private static void expect(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (ok) {
            pass++;
            System.out.printf("   %-58s PASS%n", name);
        } else {
            fail++;
            System.out.printf("   %-58s FAIL  期望=%s 实际=%s%n", name, expected, actual);
        }
    }
}
