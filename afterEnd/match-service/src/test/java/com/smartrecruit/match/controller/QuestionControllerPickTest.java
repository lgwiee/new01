package com.smartrecruit.match.controller;

import com.smartrecruit.match.dto.QuestionPageView;
import com.smartrecruit.match.dto.QuestionPickView;
import com.smartrecruit.match.dto.QuestionView;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T214 P1-6：按技能抽题的过滤口径测试。
 *
 * <p>只测 {@link QuestionController#pickFrom} 这个纯函数 —— 它承载了本单承诺的全部筛选语义：
 * tag 大小写不敏感、命中 tags 或题干、direction 精确匹配、count 钳制、结果不带答案。
 * 不连数据库、不造 JWT、不起 Spring 上下文，CI / 无 MySQL 环境也能绿。
 */
class QuestionControllerPickTest {

    /** 造一份与真实种子同形状的全量题库（47 题的规模，这里用 8 题覆盖各分支）。 */
    private static QuestionPageView bank() {
        List<QuestionView> rows = new ArrayList<>();
        rows.add(q(1L, "MySQL 索引的底层数据结构是什么？", "DATABASE", "数据库", "MEDIUM", "中等", "索引,B+树", true));
        rows.add(q(2L, "聚簇索引和非聚簇索引有什么区别？", "DATABASE", "数据库", "MEDIUM", "中等", "聚簇索引,回表", false));
        rows.add(q(3L, "什么是最左前缀原则？哪些情况会导致索引失效？", "DATABASE", "数据库", "HARD", "困难", "索引失效,最左前缀", false));
        rows.add(q(4L, "MySQL 的事务隔离级别有哪些？", "DATABASE", "数据库", "MEDIUM", "中等", "事务,隔离级别", true));
        rows.add(q(5L, "HashMap 的底层实现是什么？", "JAVA_BASIC", "Java 基础", "EASY", "简单", "HashMap,集合", true));
        rows.add(q(6L, "讲讲 == 和 equals() 的区别", "JAVA_BASIC", "Java 基础", "EASY", "简单", "equals,hashCode", false));
        rows.add(q(7L, "Spring 的 IoC 和 AOP 是怎么回事？", "SPRING", "Spring", "MEDIUM", "中等", "IoC,AOP", false));
        rows.add(q(8L, "项目中如何设计索引来优化查询？", "PROJECT", "项目深挖", "HARD", "困难", "索引,优化", false));

        QuestionPageView page = new QuestionPageView();
        page.setRecords(rows);
        page.setTotal(rows.size());
        return page;
    }

    private static QuestionView q(Long id, String question, String dirCode, String dirLabel,
                                  String diffCode, String diffLabel, String tags, boolean hasOptions) {
        QuestionView v = new QuestionView();
        v.setId(id);
        v.setQuestion(question);
        v.setDirection(dirCode);
        v.setDirectionLabel(dirLabel);
        v.setDifficulty(diffCode);
        v.setDifficultyLabel(diffLabel);
        v.setTags(tags);
        v.setHasOptions(hasOptions);
        return v;
    }

    @Test
    @DisplayName("tag=索引&count=3：返回 3 题，且每题 tags 或题干都含「索引」")
    void pickByTagReturnsThreeMatching() {
        QuestionPickView view = QuestionController.pickFrom(bank(), "索引", null, 3);

        assertThat(view.getItems()).hasSize(3);
        assertThat(view.getMatched()).isEqualTo(3);
        assertThat(view.getTotal()).isEqualTo(8);
        assertThat(view.getItems()).allSatisfy(item -> {
            String tags = item.getTags() == null ? "" : item.getTags();
            String question = item.getQuestion() == null ? "" : item.getQuestion();
            assertThat(tags.contains("索引") || question.contains("索引")).isTrue();
        });
    }

    @Test
    @DisplayName("tag 不区分大小写：INDEX / 索引 的英文标签同样命中")
    void tagIsCaseInsensitive() {
        QuestionView upper = q(9L, "Redis 的 ZSET 底层用了什么结构？", "DATABASE", "数据库",
                "MEDIUM", "中等", "REDIS,SkipList", false);
        QuestionPageView page = bank();
        page.getRecords().add(upper);

        // 中文标签大小写无意义；用英文标签验证 lower 后匹配
        QuestionPickView view = QuestionController.pickFrom(page, "redis", null, 5);
        assertThat(view.getItems()).extracting(QuestionPickView.QuestionPickItem::getId).containsExactly(9L);
    }

    @Test
    @DisplayName("题干命中：tag 不在 tags 里、只在题干里也算命中")
    void tagMatchesQuestionText() {
        // 「隔离」只在第 4 题题干里，不在它的 tags（"事务,隔离级别"）之外也算命中；
        // 用一个 tags 里完全没有、只有题干才有的词验证。
        QuestionPickView view = QuestionController.pickFrom(bank(), "底层数据结构", null, 5);
        assertThat(view.getItems()).extracting(QuestionPickView.QuestionPickItem::getId).containsExactly(1L);
    }

    @Test
    @DisplayName("direction=DATABASE：只返回数据库方向的题，忽略大小写")
    void directionFiltersExactly() {
        QuestionPickView view = QuestionController.pickFrom(bank(), null, "database", 20);

        assertThat(view.getItems()).isNotEmpty();
        assertThat(view.getItems()).allSatisfy(item -> assertThat(item.getDirection()).isEqualTo("数据库"));
        // 非数据库方向（JAVA_BASIC / SPRING / PROJECT）一概不出现
        assertThat(view.getItems()).extracting(QuestionPickView.QuestionPickItem::getId)
                .doesNotContain(5L, 6L, 7L, 8L);
    }

    @Test
    @DisplayName("tag + direction 组合：两个条件是「与」关系")
    void tagAndDirectionAreAnded() {
        QuestionPickView view = QuestionController.pickFrom(bank(), "索引", "DATABASE", 20);

        assertThat(view.getItems()).isNotEmpty();
        assertThat(view.getItems()).allSatisfy(item -> {
            assertThat(item.getDirection()).isEqualTo("数据库");
            assertThat(item.getTags()).contains("索引");
        });
        // 第 8 题（PROJECT 方向、tags 含索引）被 direction 挡掉
        assertThat(view.getItems()).extracting(QuestionPickView.QuestionPickItem::getId).doesNotContain(8L);
    }

    @Test
    @DisplayName("count 钳制：0 → 默认 5，超大 → 上限 20")
    void countIsClamped() {
        assertThat(QuestionController.pickFrom(bank(), null, null, 0).getItems()).hasSize(5);
        assertThat(QuestionController.pickFrom(bank(), null, null, 999).getItems()).hasSize(8);
    }

    @Test
    @DisplayName("无匹配：items 为空、matched=0，不抛异常")
    void noMatchReturnsEmpty() {
        QuestionPickView view = QuestionController.pickFrom(bank(), "不存在的关键词XYZ", null, 5);
        assertThat(view.getItems()).isEmpty();
        assertThat(view.getMatched()).isZero();
        assertThat(view.getTotal()).isEqualTo(8);
    }

    @Test
    @DisplayName("结果项字段：带中文方向/难度标签与 hasOptions，不含答案")
    void itemFieldsAreCompleteButNoAnswer() {
        QuestionPickView view = QuestionController.pickFrom(bank(), "索引", null, 1);
        QuestionPickView.QuestionPickItem item = view.getItems().get(0);

        assertThat(item.getId()).isEqualTo(1L);
        assertThat(item.getQuestion()).contains("索引");
        assertThat(item.getDirection()).isEqualTo("数据库");
        assertThat(item.getDifficulty()).isEqualTo("中等");
        assertThat(item.getTags()).contains("索引");
        assertThat(item.isHasOptions()).isTrue();
        // 抽题项类型本身就没有 answer / analysis 字段（编译期保证答案不下发）
        List<String> fieldNames = new ArrayList<>();
        for (java.lang.reflect.Field f : QuestionPickView.QuestionPickItem.class.getDeclaredFields()) {
            fieldNames.add(f.getName());
        }
        assertThat(fieldNames).doesNotContain("answer", "analysis", "optionsJson", "correctOption");
    }
}
