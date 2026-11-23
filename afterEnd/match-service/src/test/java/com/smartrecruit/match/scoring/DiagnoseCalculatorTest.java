package com.smartrecruit.match.scoring;

import com.smartrecruit.match.dto.DiagnoseResponse;
import com.smartrecruit.match.dto.DiagnoseSkillView;
import com.smartrecruit.match.scoring.model.JobSkillRow;
import com.smartrecruit.match.scoring.model.ResumeSkillRow;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T211：诊断覆盖率的纯计算契约。
 *
 * <p>只锁这一单对外承诺的四件事（都能用 SQL 复核）：
 * <ol>
 *   <li>coverage = Σweight(hit) / Σweight(job)；</li>
 *   <li>岗位无技能 → coverage=null + reason=no_job_skill，<b>不猜标题</b>；</li>
 *   <li>简历无技能 → coverage=0 + advice（不是 null，也不是 500）；</li>
 *   <li>权重缺失 → 按技能条数，且缺失技能按 weight 降序、频次降序排。</li>
 * </ol>
 *
 * <p>不连库、不起 Spring：这条用例在没有 MySQL 的机器上也应该是绿的。
 */
class DiagnoseCalculatorTest {

    @Test
    @DisplayName("有技能数据：按权重算覆盖率，hit/missing 按集合运算")
    void computesCoverageByWeight() {
        List<JobSkillRow> jobSkills = Arrays.asList(
                jobSkill(12L, "Java", 3),
                jobSkill(31L, "Redis", 2),
                jobSkill(44L, "Kafka", 1));
        List<ResumeSkillRow> resumeSkills = Arrays.asList(
                resumeSkill(12L, "Java"),
                resumeSkill(99L, "MySQL"));

        DiagnoseResponse response = DiagnoseCalculator.compute(jobSkills, resumeSkills, Collections.emptyMap());

        // Σweight(hit)=3，Σweight(job)=3+2+1=6 → 0.50
        assertThat(response.getCoverage()).isEqualTo(0.5);
        assertThat(response.getReason()).isNull();
        assertThat(names(response.getHitSkills())).containsExactly("Java");
        assertThat(names(response.getMissingSkills())).containsExactly("Redis", "Kafka");
        assertThat(response.getAdvice()).isEmpty();
        assertThat(response.getDisclaimer()).isEqualTo(DiagnoseCalculator.DISCLAIMER);
    }

    @Test
    @DisplayName("岗位无技能数据：coverage=null + reason=no_job_skill，不拿标题猜")
    void noJobSkillReturnsNullCoverage() {
        DiagnoseResponse response = DiagnoseCalculator.compute(
                Collections.emptyList(),
                Arrays.asList(resumeSkill(12L, "Java")),
                Collections.emptyMap());

        assertThat(response.getCoverage()).isNull();
        assertThat(response.getReason()).isEqualTo(DiagnoseCalculator.REASON_NO_JOB_SKILL);
        assertThat(response.getHitSkills()).isEmpty();
        assertThat(response.getMissingSkills()).isEmpty();
        // 没有数据就没有建议 —— 不能凭空给"补什么"
        assertThat(response.getAdvice()).isEmpty();
    }

    @Test
    @DisplayName("简历无技能数据：coverage=0 + 提示先完善技能（不是算不出来）")
    void noResumeSkillReturnsZeroWithAdvice() {
        List<JobSkillRow> jobSkills = Arrays.asList(
                jobSkill(12L, "Java", 3),
                jobSkill(31L, "Redis", 2));

        DiagnoseResponse response = DiagnoseCalculator.compute(jobSkills, null, Collections.emptyMap());

        assertThat(response.getCoverage()).isEqualTo(0.0);
        assertThat(response.getReason()).isNull();
        assertThat(response.getHitSkills()).isEmpty();
        assertThat(names(response.getMissingSkills())).containsExactly("Java", "Redis");
        assertThat(response.getAdvice()).containsExactly(DiagnoseCalculator.ADVICE_FILL_RESUME_SKILL);
    }

    @Test
    @DisplayName("权重缺失（全为 null）：退回技能条数口径，覆盖率不变形")
    void nullWeightsFallBackToCounts() {
        List<JobSkillRow> jobSkills = Arrays.asList(
                jobSkill(12L, "Java", null),
                jobSkill(31L, "Redis", null),
                jobSkill(44L, "Kafka", null),
                jobSkill(55L, "MySQL", null));
        List<ResumeSkillRow> resumeSkills = Arrays.asList(
                resumeSkill(12L, "Java"),
                resumeSkill(55L, "MySQL"));

        DiagnoseResponse response = DiagnoseCalculator.compute(jobSkills, resumeSkills, Collections.emptyMap());

        // 4 个要求命中 2 个 → 0.50（若误按 weight=0 求和，分母会是 0 → NaN）
        assertThat(response.getCoverage()).isEqualTo(0.5);
        assertThat(response.getHitSkills()).hasSize(2);
        assertThat(response.getMissingSkills()).hasSize(2);
    }

    @Test
    @DisplayName("缺失技能排序：weight 降序 → 全库频次降序 → id 升序")
    void sortsMissingByWeightThenFrequency() {
        List<JobSkillRow> jobSkills = Arrays.asList(
                jobSkill(44L, "Kafka", 1),
                jobSkill(31L, "Redis", 2),
                jobSkill(61L, "Docker", 2),
                jobSkill(12L, "Java", 5));
        // Redis 与 Docker 同权重（2），但 Redis 在全库被 90 个岗位要求 → 排在 Docker 前面
        Map<Long, Integer> frequency = new HashMap<>();
        frequency.put(31L, 90);
        frequency.put(61L, 3);

        DiagnoseResponse response = DiagnoseCalculator.compute(
                jobSkills, Collections.emptyList(), frequency);

        assertThat(names(response.getMissingSkills())).containsExactly("Java", "Redis", "Docker", "Kafka");
    }

    @Test
    @DisplayName("权重与频次都相同时：按 skillId 升序兜底，保证多次调用顺序一致")
    void keepsStableOrderWhenWeightAndFrequencyTie() {
        List<JobSkillRow> jobSkills = Arrays.asList(
                jobSkill(61L, "Docker", 1),
                jobSkill(31L, "Redis", 1),
                jobSkill(12L, "Java", 1));

        DiagnoseResponse first = DiagnoseCalculator.compute(jobSkills, null, null);
        DiagnoseResponse second = DiagnoseCalculator.compute(jobSkills, null, null);

        assertThat(names(first.getMissingSkills())).containsExactly("Java", "Redis", "Docker");
        assertThat(names(second.getMissingSkills())).isEqualTo(names(first.getMissingSkills()));
    }

    @Test
    @DisplayName("同一技能在岗位清单里重复出现：只出一条 chip，权重取最大，且都算进分母")
    void dedupesChipButKeepsDenominator() {
        List<JobSkillRow> jobSkills = Arrays.asList(
                jobSkill(12L, "Java", 1),
                jobSkill(12L, "Java", 3),
                jobSkill(31L, "Redis", 2));
        List<ResumeSkillRow> resumeSkills = Collections.singletonList(resumeSkill(12L, "Java"));

        DiagnoseResponse response = DiagnoseCalculator.compute(jobSkills, resumeSkills, Collections.emptyMap());

        // 分母 1+3+2=6，分子 1+3=4 → 0.67；chip 只有一条 Java(weight 3)
        assertThat(response.getCoverage()).isEqualTo(0.67);
        assertThat(response.getHitSkills()).hasSize(1);
        assertThat(response.getHitSkills().get(0).getWeight()).isEqualTo(3);
    }

    private static JobSkillRow jobSkill(Long skillId, String name, Integer weight) {
        JobSkillRow row = new JobSkillRow();
        row.setSkillId(skillId);
        row.setSkillName(name);
        row.setWeight(weight);
        return row;
    }

    private static ResumeSkillRow resumeSkill(Long skillId, String name) {
        ResumeSkillRow row = new ResumeSkillRow();
        row.setSkillId(skillId);
        row.setSkillName(name);
        return row;
    }

    private static List<String> names(List<DiagnoseSkillView> views) {
        List<String> out = new ArrayList<>();
        for (DiagnoseSkillView view : views) {
            out.add(view.getName());
        }
        return out;
    }
}
