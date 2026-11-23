package com.smartrecruit.match.scoring;

import com.smartrecruit.match.dto.DiagnoseResponse;
import com.smartrecruit.match.dto.DiagnoseSkillView;
import com.smartrecruit.match.scoring.model.JobSkillRow;
import com.smartrecruit.match.scoring.model.ResumeSkillRow;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 简历诊断的<b>纯计算内核</b>（T211）。
 *
 * <p><b>为什么单独拎成一个静态类</b>：覆盖率是这一单里最容易被质疑的数字
 * （"你这个 0.67 是怎么来的"），所以它必须能被"喂两个列表直接算"地复现，
 * 而不是藏在一次 SQL + 一次跨服务调用后面。装配（Feign / Mapper）在
 * {@link com.smartrecruit.match.service.impl.DiagnoseServiceImpl}，算数在这里。
 *
 * <p>规则照 {@code docs/prompts/03-resume-diagnose.md}，逐条对应：
 * <pre>
 * hit      = resume_skill ∩ job_skill
 * missing  = job_skill − resume_skill
 * coverage = Σweight(hit) / Σweight(job_skill)      # 若无权重，按技能条数
 * 排序      = missing 按 weight 降序、再按 skill 出现频次降序
 * </pre>
 *
 * <p><b>刻意不做的事</b>：不查 {@code skill_relation}（"Redis → 缓存"这类关系图）。
 * 关系图能让覆盖率好看，但也会让"为什么命中"变得不可复核 —— 而这一单的全部价值
 * 就在于用户能拿 SQL 自己核对一遍。关系图是匹配分（04）的口径，不是这里的。
 */
public final class DiagnoseCalculator {

    /** 岗位无技能数据时的固定 reason，前端据此显示"该岗位缺少技能信息，无法诊断"。 */
    public static final String REASON_NO_JOB_SKILL = "no_job_skill";

    /**
     * 免责声明。<b>不是客套话</b>：覆盖率只是"JD 标签命中率"，
     * 与是否录用没有因果关系，所以这句话必须随每一次响应回去，由前端原样展示。
     */
    public static final String DISCLAIMER = "覆盖率按岗位技能权重计算；技能数据来自岗位标签，不代表录用概率";

    /** 简历无技能时的提示（advice 里唯一会产生内容的一条，其余情况 advice 为空）。 */
    public static final String ADVICE_FILL_RESUME_SKILL = "先完善简历技能部分：该岗位要求的技能，你简历里还没有对应标签，补上后再来诊断。";

    private DiagnoseCalculator() {
    }

    /**
     * 算一对（简历, 岗位）的覆盖率。
     *
     * @param jobSkills      岗位技能（{@code job_skill} 行，weight 可能为 null）
     * @param resumeSkills   简历技能（{@code resume_skill} 行）
     * @param skillFrequency 技能在全库岗位里的出现频次，用于排序；可为 null
     * @return 永远不会是 null；"算不出来"用 {@code coverage=null + reason} 表达
     */
    public static DiagnoseResponse compute(List<JobSkillRow> jobSkills,
                                          List<ResumeSkillRow> resumeSkills,
                                          Map<Long, Integer> skillFrequency) {
        DiagnoseResponse response = new DiagnoseResponse();
        response.setDisclaimer(DISCLAIMER);

        // 先滤掉脏行（job_skill 理论上不会有不带 skill_id 的记录，但分母必须干净：
        // 一条脏行混进来就会让"用 SQL 手工核对条数"对不上）。
        List<JobSkillRow> validJobSkills = new ArrayList<>();
        if (jobSkills != null) {
            for (JobSkillRow row : jobSkills) {
                if (row != null && row.getSkillId() != null) {
                    validJobSkills.add(row);
                }
            }
        }

        // ---- ① 岗位无技能数据：算不出来，且**不许**用标题猜 ----
        if (validJobSkills.isEmpty()) {
            response.setCoverage(null);
            response.setReason(REASON_NO_JOB_SKILL);
            return response;
        }

        Set<Long> resumeSkillIds = new LinkedHashSet<>();
        if (resumeSkills != null) {
            for (ResumeSkillRow row : resumeSkills) {
                if (row != null && row.getSkillId() != null) {
                    resumeSkillIds.add(row.getSkillId());
                }
            }
        }

        // 简历技能已按 skill_id 去重（同一技能被打了两次标签时不能重复计 hit）。
        // 岗位侧不去重：job_skill 是"要求清单"，同一技能重复出现本身就是更强的要求，
        // 而且覆盖率的分子分母必须来自同一份清单，否则比例会失真。
        List<JobSkillRow> hit = new ArrayList<>();
        List<JobSkillRow> missing = new ArrayList<>();
        for (JobSkillRow row : validJobSkills) {
            if (resumeSkillIds.contains(row.getSkillId())) {
                hit.add(row);
            } else {
                missing.add(row);
            }
        }

        // ---- ② 简历无技能数据：覆盖率是真的 0（不是"算不出来"） ----
        if (resumeSkillIds.isEmpty()) {
            response.setCoverage(0.0);
            // 这一支也要排序：它返回的 missing 就是"该补哪些技能"的清单，
            // 不排的话顺序等于 job_skill.id（JD 抄写顺序），对用户毫无信息量。
            response.setMissingSkills(toViews(sortMissing(missing, skillFrequency)));
            response.getAdvice().add(ADVICE_FILL_RESUME_SKILL);
            return response;
        }

        // ---- ③ 正常计算 ----
        int totalWeight = sumWeight(validJobSkills);
        int hitWeight = sumWeight(hit);
        if (totalWeight > 0) {
            response.setCoverage(scale(hitWeight, totalWeight));
        } else {
            // "若无权重，按技能条数"：weight 全为 0 / null 时退回条数口径，
            // 否则分母是 0，覆盖率会变成 NaN。
            response.setCoverage(scale(hit.size(), validJobSkills.size()));
        }

        response.setHitSkills(toViews(hit));
        response.setMissingSkills(toViews(sortMissing(missing, skillFrequency)));
        return response;
    }

    /**
     * 缺失技能排序：weight 降序 → 全库出现频次降序 → 原始 id 升序。
     *
     * <p>第三个关键字不是凑数的：频次查询只覆盖"缺失的那几个技能"，
     * 查不到时频次一律按 0 处理，全靠 id 升序兜底，保证同一对简历-岗位
     * 任意次调用顺序完全一致（可复现，也是单测能断言顺序的前提）。
     */
    static List<JobSkillRow> sortMissing(List<JobSkillRow> missing, Map<Long, Integer> skillFrequency) {
        List<JobSkillRow> sorted = new ArrayList<>(missing);
        // 先把 id 升序定下来，再用稳定排序压上前两个关键字 —— 逆序做会丢兜底。
        sorted.sort(Comparator.comparing(JobSkillRow::getSkillId));
        sorted.sort(Comparator
                .comparingInt((JobSkillRow r) -> weightOf(r.getWeight())).reversed()
                .thenComparing(Comparator.comparingInt(
                        (JobSkillRow r) -> frequencyOf(skillFrequency, r.getSkillId())).reversed()));
        return sorted;
    }

    private static int frequencyOf(Map<Long, Integer> skillFrequency, Long skillId) {
        if (skillFrequency == null || skillId == null) {
            return 0;
        }
        Integer cnt = skillFrequency.get(skillId);
        return cnt == null ? 0 : cnt;
    }

    /** 权重口径：null 或负数一律按 1 —— 与"没写权重"的实际含义一致。 */
    static int weightOf(Integer weight) {
        return weight == null || weight < 0 ? 1 : weight;
    }

    private static int sumWeight(List<JobSkillRow> rows) {
        int sum = 0;
        for (JobSkillRow row : rows) {
            if (row == null || row.getSkillId() == null) {
                continue;
            }
            sum += weightOf(row.getWeight());
        }
        return sum;
    }

    private static Double scale(int numerator, int denominator) {
        if (denominator <= 0) {
            return 0.0;
        }
        return BigDecimal.valueOf(numerator)
                .divide(BigDecimal.valueOf(denominator), 2, RoundingMode.HALF_UP)
                .doubleValue();
    }

    /**
     * 行 → 视图。同一 skillId 在岗位清单里出现多次时合并成一条 chip
     * （否则前端会出现两个一模一样的"Redis"），权重取最大值。
     */
    private static List<DiagnoseSkillView> toViews(List<JobSkillRow> rows) {
        Map<Long, DiagnoseSkillView> byId = new LinkedHashMap<>();
        for (JobSkillRow row : rows) {
            if (row == null || row.getSkillId() == null) {
                continue;
            }
            DiagnoseSkillView exist = byId.get(row.getSkillId());
            if (exist == null) {
                byId.put(row.getSkillId(),
                        new DiagnoseSkillView(row.getSkillId(), row.getSkillName(), weightOf(row.getWeight())));
            } else if (weightOf(row.getWeight()) > exist.getWeight()) {
                exist.setWeight(weightOf(row.getWeight()));
            }
        }
        return new ArrayList<>(byId.values());
    }
}
