package com.smartrecruit.match.scoring;

import com.smartrecruit.match.dto.ApplyQueueScoreDetail;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;

/** T221 §2 的四项打分口径：40/20/20/20，缺信息给中性分，reason 前缀可回读。 */
class ApplyQueueScorerTest {

    @Test
    @DisplayName("技能全命中 + 薪资城市标题都满足 = 100 分，四分项各自正确")
    void allDimensionsFull() {
        ApplyQueueScorer.Breakdown b = ApplyQueueScorer.score(
                "Java", "长沙", "10-20K",
                Arrays.asList("Java", "MySQL", "Redis"),
                " Java 开发工程师", "长沙", "岳麓区", "15-25K",
                Arrays.asList("Java", "MySQL", "Redis"));

        assertThat(b.skill).isEqualTo(40);
        assertThat(b.salary).isEqualTo(20);
        assertThat(b.city).isEqualTo(20);
        assertThat(b.title).isEqualTo(20);
        assertThat(b.total).isEqualTo(100);
        assertThat(b.hitSkills).containsExactly("Java", "MySQL", "Redis");
        assertThat(b.missSkills).isEmpty();
    }

    @Test
    @DisplayName("技能一半命中 + 薪资低于期望 + 城市不符 + 标题不命中")
    void partialAndMismatch() {
        ApplyQueueScorer.Breakdown b = ApplyQueueScorer.score(
                "Python", "长沙", "20-30K",
                Collections.singletonList("Java"),
                "前端工程师", "北京", null, "8-10K",
                Arrays.asList("Java", "MySQL"));

        assertThat(b.skill).isEqualTo(20);   // 1/2 × 40
        assertThat(b.salary).isEqualTo(0);   // 期望下限 20，岗位上限 10，差 10K → 扣满
        assertThat(b.city).isZero();
        assertThat(b.title).isZero();
        assertThat(b.total).isEqualTo(20); // 20 + 0 + 0 + 0
        assertThat(b.hitSkills).containsExactly("Java");
        assertThat(b.missSkills).containsExactly("MySQL");
    }

    @Test
    @DisplayName("期望/岗位薪资任一缺失 → 10 分中性；岗位没写技能 → 20 分中性")
    void neutralWhenNoExpectation() {
        ApplyQueueScorer.Breakdown b = ApplyQueueScorer.score(
                "Java", null, null, null,
                "Java 开发", "长沙", null, null, null);

        assertThat(b.salary).isEqualTo(10);
        assertThat(b.city).isEqualTo(10);
        assertThat(b.skill).isEqualTo(20);
        assertThat(b.title).isEqualTo(20);
    }

    @Test
    @DisplayName("技能名大小写/连字符/空格归一后仍能命中")
    void skillNormalization() {
        assertThat(ApplyQueueScorer.normalize("Spring Boot")).isEqualTo("springboot");
        assertThat(ApplyQueueScorer.normalize("spring-boot")).isEqualTo("springboot");
        ApplyQueueScorer.Breakdown b = ApplyQueueScorer.score(
                "Java", null, null, Collections.singletonList("SpringBoot"),
                "Java 开发", null, null, null, Collections.singletonList("spring-boot"));
        assertThat(b.skill).isEqualTo(40);
    }

    @Test
    @DisplayName("reason 的固定前缀可被解析回四分项，页面展开理由靠它")
    void reasonRoundTrip() {
        ApplyQueueScorer.Breakdown b = ApplyQueueScorer.score(
                "Java", "长沙", "10-20K", Arrays.asList("Java", "MySQL"),
                "Java 开发", "长沙", null, "12-18K", Arrays.asList("Java", "MySQL", "Redis"));

        ApplyQueueScoreDetail detail = ApplyQueueScorer.parseScoreDetail(b.reason);
        assertThat(detail.getSkill()).isEqualTo(b.skill);
        assertThat(detail.getSalary()).isEqualTo(b.salary);
        assertThat(detail.getCity()).isEqualTo(b.city);
        assertThat(detail.getTitle()).isEqualTo(b.title);
        assertThat(b.reason).contains("命中").contains("缺失 Redis");
    }

    @Test
    @DisplayName("旧数据 reason 没有前缀时返回全 0，不抛异常")
    void parseLegacyReason() {
        ApplyQueueScoreDetail detail = ApplyQueueScorer.parseScoreDetail("老数据，只有一句理由");
        assertThat(detail.getSkill()).isZero();
        assertThat(detail.getSalary()).isZero();
        assertThat(detail.getCity()).isZero();
        assertThat(detail.getTitle()).isZero();
    }

    @Test
    @DisplayName("薪资解析：区间 / 单值 K / 日薪不解析")
    void salaryParsing() {
        assertThat(ApplyQueueScorer.parseKRange("15-30K")).containsExactly(15, 30);
        assertThat(ApplyQueueScorer.parseKRange("15K")).containsExactly(15, 15);
        assertThat(ApplyQueueScorer.parseKRange("150-200元/天")).isNull();
    }

    @Test
    @DisplayName("城市归一后匹配：期望「广州市」+ 岗位「广州·越秀区·东风中路」→ 20 分")
    void cityMatchesAfterNormalization() {
        ApplyQueueScorer.Breakdown b = ApplyQueueScorer.score(
                "Java", "广州市", "10-20K",
                Arrays.asList("Java"),
                "Java 开发工程师", "广州·越秀区·东风中路", null, "15-25K",
                Arrays.asList("Java"));

        assertThat(b.city).isEqualTo(20);
        assertThat(b.reason).contains("地点与期望一致");
    }

    @Test
    @DisplayName("城市 0 分时 reason 不得出现「一致」，须写「城市与期望不符」")
    void reasonCityTextFollowsScore() {
        ApplyQueueScorer.Breakdown b = ApplyQueueScorer.score(
                "Java", "长沙", "10-20K",
                Arrays.asList("Java"),
                "Java 开发工程师", "北京", null, "15-25K",
                Arrays.asList("Java"));

        assertThat(b.city).isZero();
        assertThat(b.reason).doesNotContain("一致");
        assertThat(b.reason).contains("城市与期望不符");
    }
}
