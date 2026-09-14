package com.smartrecruit.match.scoring;

import com.smartrecruit.match.scoring.model.JobProfile;
import com.smartrecruit.match.scoring.model.JobSkillRef;
import com.smartrecruit.match.scoring.model.MatchScoreResult;
import com.smartrecruit.match.scoring.model.RequirementScore;
import com.smartrecruit.match.scoring.model.ResumeProfile;
import com.smartrecruit.match.scoring.model.SkillRelationRow;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 打分引擎的离线自检入口 —— 把需求书「验收 4 / 6 / 7」变成可重复执行的一条命令。
 *
 * <p>为什么需要它：{@link MatchScoringEngine} 里那 4 个 {@code public static} 断言方法
 * （{@code hasRelation} / {@code dimensionsSumEqualsTotal} / {@code statedQuotesAreVerbatim} /
 * {@code gapsAreGrounded}）原来全仓零调用，验收 4/6/7 当时是人工核的、不可复现。
 * 这个类不引入任何测试框架，只用一个 {@code main} 真的去调那 4 个方法。
 *
 * <p>它刻意不碰数据库、不碰 Spring：自己造一份最小但真实可打分的
 * {@link ResumeProfile} / {@link JobProfile} / {@link SkillRelationGraph}，喂给
 * {@link MatchScoringEngine#score} 拿到结果，再对结果做断言 —— 断言的对象是<b>引擎真实产出</b>，
 * 不是手搓的假数据。
 *
 * <p>运行（在 {@code afterEnd} 目录下）：
 * <pre>
 * java -cp "match-service\target\classes;common\target\classes;$(cat match-service/target/cp.txt)" \
 *      com.smartrecruit.match.scoring.ScoringSelfCheck
 * </pre>
 *
 * <p>证明断言不是摆设：加 {@code --break=<名称>} 会故意破坏对应条件，
 * 那一条就必须报 FAIL 并以非 0 退出（名称：relation / dimensions / stated / gaps）。
 *
 * <p>ponytail 口径：这是<b>最小自检</b>，不是测试套件 —— 没有 fixture、没有套件、没有框架。
 * 它属于"消除 bloat"而不是"增加 bloat"，不要删。
 */
public final class ScoringSelfCheck {

    /**
     * 自检用的 JD 原文。
     *
     * <p>必须包含「技能：」这一段：引擎的 {@link MatchScoringEngine#extractSkillSegment} 靠它
     * 抽出技能清单，而 stated 证据的 {@code jdQuote} 就出自这里 —— 验收 6 要断言
     * "jdQuote 是 description 里原样子串"，所以这段文本的标点（中文顿号「、」和句号）不能改。
     */
    private static final String JD_DESCRIPTION =
            "岗位职责：参与后端服务开发，与前端协作完成需求交付。"
                    + "技能：Java、Spring Boot、MySQL、Redis、Docker。"
                    + "任职要求：熟悉微服务架构，具备良好的沟通能力。";

    private ScoringSelfCheck() {
    }

    public static void main(String[] args) {
        String breakWhat = parseBreak(args);

        SkillRelationGraph graph = buildGraph();
        ResumeProfile resume = buildResume();
        JobProfile job = buildJob();

        // 打分引擎的真实产出 —— 后面 4 条断言全部针对它，而不是针对手搓的假对象。
        MatchScoreResult result = MatchScoringEngine.score(resume, job, graph);

        int statedCount = 0;
        for (RequirementScore req : result.getRequirements()) {
            if (MatchScoreConstants.EVIDENCE_STATED.equals(req.getEvidence())) {
                statedCount++;
            }
        }

        System.out.println("=== MatchScoringEngine 自检（验收 4/6/7 的断言入口）===");
        System.out.println("样例：total=" + result.getTotal() + " band=" + result.getBand()
                + " 维度数=" + result.getDimensions().size()
                + " 要求数=" + result.getRequirements().size()
                + " stated数=" + statedCount
                + " gaps=" + result.getGaps());

        int failed = 0;

        // ---------- 断言 1：技能关系图能不能被"外部直接问"（验收 5 的最近命中依赖它） ----------
        boolean relationOk = MatchScoringEngine.hasRelation(graph, 2L, 3L)
                && MatchScoringEngine.hasRelation(graph, 3L, 2L)   // 无向图，反向也必须成立
                && !MatchScoringEngine.hasRelation(graph, 1L, 6L); // Java 与 Docker 之间没有关系
        if ("relation".equals(breakWhat)) {
            // 故意问一对不存在关系的技能，这条必须失败
            relationOk = MatchScoringEngine.hasRelation(graph, 1L, 6L);
        }
        failed += report("1/hasRelation", relationOk,
                "Spring(2)~SpringBoot(3) 双向命中；Java(1)~Docker(6) 无关系");

        // ---------- 断言 2：五维得分之和 = 总分（验收 4） ----------
        boolean dimensionsOk = MatchScoringEngine.dimensionsSumEqualsTotal(result);
        if ("dimensions".equals(breakWhat)) {
            // 故意给技能维加 1 分，等式必须被打破
            BigDecimal backup = result.getDimensions().get(0).getScore();
            result.getDimensions().get(0).setScore(backup.add(BigDecimal.ONE));
            dimensionsOk = MatchScoringEngine.dimensionsSumEqualsTotal(result);
            result.getDimensions().get(0).setScore(backup);
        }
        failed += report("2/dimensionsSumEqualsTotal", dimensionsOk,
                "五维之和须分毫不差等于 total=" + result.getTotal());

        // ---------- 断言 3：stated 证据必须带 JD 原文（验收 6） ----------
        // 先要求"确实存在 stated 条目"，否则断言会因空集而假通过。
        boolean statedOk = statedCount > 0
                && MatchScoringEngine.statedQuotesAreVerbatim(result, JD_DESCRIPTION);
        if ("stated".equals(breakWhat)) {
            // 故意把「技能：…」整段从 description 里删掉，jdQuote 就不再是原样子串
            String mangled = JD_DESCRIPTION.replace("技能：Java、Spring Boot、MySQL、Redis、Docker", "");
            statedOk = MatchScoringEngine.statedQuotesAreVerbatim(result, mangled);
        }
        failed += report("3/statedQuotesAreVerbatim", statedOk,
                "stated 条目 " + statedCount + " 条，其 jdQuote 必须原样出现在 JD 中");

        // ---------- 断言 4：gaps 不许编造（验收 7） ----------
        // 同样先要求 gaps 非空，否则"每个 gap 都在岗位技能里且不在简历里"对空集恒真。
        boolean gapsOk = !result.getGaps().isEmpty()
                && MatchScoringEngine.gapsAreGrounded(result, job, resume);
        if ("gaps".equals(breakWhat)) {
            // 故意把缺口技能塞进简历，gaps 就不再"真的不在简历里"
            resume.getSkillNames().addAll(result.getGaps());
            gapsOk = MatchScoringEngine.gapsAreGrounded(result, job, resume);
        }
        failed += report("4/gapsAreGrounded", gapsOk,
                "gaps 里 " + result.getGaps().size() + " 个技能须全在岗位技能内、且全不在简历内");

        System.out.println("---------------------------------------------");
        if (failed == 0) {
            System.out.println("自检通过：4/4。验收 4/6/7 的断言入口已真实执行。");
            System.exit(0);
        } else {
            System.out.println("自检失败：" + failed + "/4 条断言不成立。");
            System.exit(1);
        }
    }

    private static int report(String name, boolean ok, String detail) {
        System.out.println((ok ? "[PASS] " : "[FAIL] ") + name + " —— " + detail);
        return ok ? 0 : 1;
    }

    private static String parseBreak(String[] args) {
        if (args == null) {
            return "";
        }
        for (String arg : args) {
            if (arg != null && arg.startsWith("--break=")) {
                return arg.substring("--break=".length());
            }
        }
        return "";
    }

    // ============================ 自检数据 ============================

    /**
     * 技能关系图：只放一条真实语义的关系。
     * Java(1) / Spring(2) / SpringBoot(3) / MySQL(4) / Redis(5) / Docker(6)。
     */
    private static SkillRelationGraph buildGraph() {
        List<SkillRelationRow> rows = new ArrayList<>();
        // Spring 与 Spring Boot 同义，部分匹配系数 0.90（与库里 skill_relation 的 0.90 一致）
        rows.add(relation(2L, 3L, 1, "0.90"));
        return new SkillRelationGraph(rows);
    }

    /** 简历侧：会 Java / Spring / MySQL，缺 Redis / Docker —— 保证 gaps 非空。 */
    private static ResumeProfile buildResume() {
        ResumeProfile resume = new ResumeProfile();
        resume.setResumeId(1L);
        resume.setFullName("自检同学");
        resume.setExpectedCity("长沙");
        resume.setExpectedSalary("12-18K");
        resume.setSummary("在校期间独立完成 3 个 Java Web 课程项目，熟悉 Spring 生态。");
        resume.setDegree("大专");
        resume.setWorkMonths(6);
        addSkill(resume, 1L, "Java");
        addSkill(resume, 2L, "Spring");
        addSkill(resume, 4L, "MySQL");
        resume.setResumeText((resume.getSummary() + " Java Spring MySQL").toLowerCase());
        return resume;
    }

    /** 岗位侧：要求 5 个技能，其中 Spring Boot 靠关系图与简历的 Spring 相近命中。 */
    private static JobProfile buildJob() {
        JobProfile job = new JobProfile();
        job.setId(9001L);
        job.setTitle("Java 开发工程师");
        job.setCompanyName("自检科技");
        job.setCity("长沙岳麓区");
        job.setSalaryRange("10-15K");
        job.setExperienceRequired("1-3年");
        job.setEducationRequired("大专");
        job.setDescription(JD_DESCRIPTION);
        // 顺序 = job_skill.id 升序，即 JD 技能清单的排位（影响重要性判定）
        job.getSkills().add(jobSkill(1L, "Java"));
        job.getSkills().add(jobSkill(3L, "Spring Boot"));
        job.getSkills().add(jobSkill(4L, "MySQL"));
        job.getSkills().add(jobSkill(5L, "Redis"));
        job.getSkills().add(jobSkill(6L, "Docker"));
        return job;
    }

    private static void addSkill(ResumeProfile resume, Long id, String name) {
        resume.getSkillIds().add(id);
        resume.getSkillNames().add(name);
        resume.getSkillNameById().put(id, name);
    }

    private static JobSkillRef jobSkill(Long id, String name) {
        JobSkillRef ref = new JobSkillRef();
        ref.setSkillId(id);
        ref.setSkillName(name);
        ref.setWeight(1);
        return ref;
    }

    private static SkillRelationRow relation(Long parent, Long child, int type, String weight) {
        SkillRelationRow row = new SkillRelationRow();
        row.setParentSkillId(parent);
        row.setChildSkillId(child);
        row.setRelationType(type);
        row.setWeight(new BigDecimal(weight));
        return row;
    }
}
