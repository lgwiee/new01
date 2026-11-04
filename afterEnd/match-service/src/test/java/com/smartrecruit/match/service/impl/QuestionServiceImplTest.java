package com.smartrecruit.match.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.match.dto.QuestionDetailView;
import com.smartrecruit.match.dto.QuestionPageView;
import com.smartrecruit.match.dto.QuestionView;
import com.smartrecruit.match.entity.InterviewQuestion;
import com.smartrecruit.match.mapper.InterviewQuestionMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * T169：题库服务层的契约测试。
 *
 * <p>只锁三件本单承诺过的事，不重复测已有的筛选/分页逻辑：
 * <ol>
 *   <li>列表带 {@code hasOptions}，但**不带**选项正文、答案、解析；</li>
 *   <li>详情把选项解析成数组 + {@code correctOption}；</li>
 *   <li>坏 JSON 只降级（options=null），**不抛 500**。</li>
 * </ol>
 *
 * <p>用 Mockito 顶掉 mapper，不连数据库、不起 Spring 上下文 —— 这条用例在 CI / 无 MySQL
 * 的环境里也该是绿的。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class QuestionServiceImplTest {

    private static final String OK_JSON = "[{\"key\":\"A\",\"text\":\"== 比的是引用地址，equals 比内容\"},"
            + "{\"key\":\"B\",\"text\":\"equals 默认实现就是 ==，重写后比内容\"},"
            + "{\"key\":\"C\",\"text\":\"基本类型只能用 equals，不能用 ==\"},"
            + "{\"key\":\"D\",\"text\":\"hashCode 与 equals 没有任何约定关系\"}]";

    @Mock
    private InterviewQuestionMapper mapper;

    @InjectMocks
    private QuestionServiceImpl service;

    /**
     * MyBatis-Plus 的 Lambda 条件构造器依赖实体元数据缓存，而这份缓存平时是 Spring 启动时
     * 由 MyBatis 扫描 Mapper 建好的。纯单元测试不起容器，所以这里手工登记一次。
     * 没有这一步，{@code wrapper.select(InterviewQuestion::getId)} 会报
     * "can not find lambda cache for this entity"。
     */
    @BeforeEach
    void initTableInfoCache() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                InterviewQuestion.class);
    }

    private static InterviewQuestion row(long id, String optionsJson, String correctOption) {
        InterviewQuestion q = new InterviewQuestion();
        q.setId(id);
        q.setDirection("JAVA_BASIC");
        q.setDifficulty("EASY");
        q.setQuestion("== 和 equals() 有什么区别？");
        q.setAnswer("参考答案原文，不该出现在列表里");
        q.setAnalysis("解析原文，也不该出现在列表里");
        q.setTags("equals,hashCode");
        q.setOptionsJson(optionsJson);
        q.setCorrectOption(correctOption);
        return q;
    }

    // ---------------------------------------------------------------- 列表

    @Test
    @DisplayName("列表：有选项的题 hasOptions=true，答案/解析/选项正文都不下发")
    void listMarksHasOptionsButHidesHeavyFields() throws Exception {
        Page<InterviewQuestion> page = new Page<>(1, 10);
        page.setRecords(List.of(row(1L, OK_JSON, "B"), row(2L, null, null)));
        page.setTotal(2);
        when(mapper.selectPage(any(), any())).thenReturn(page);

        QuestionPageView view = service.list(null, null, 1, 10);

        assertThat(view.getRecords()).hasSize(2);
        QuestionView choice = view.getRecords().get(0);
        QuestionView essay = view.getRecords().get(1);
        assertThat(choice.isHasOptions()).isTrue();
        assertThat(essay.isHasOptions()).isFalse();
        // 中文标签仍由后端翻译，前端不维护第二份字典
        assertThat(choice.getDirectionLabel()).isNotBlank();
        assertThat(choice.getDifficultyLabel()).isNotBlank();

        String json = new ObjectMapper().writeValueAsString(view.getRecords());
        assertThat(json).contains("hasOptions");
        assertThat(json).doesNotContain("optionsJson", "options_json", "correctOption", "answer", "analysis");
        // 选项正文一个字都不该漏出去
        assertThat(json).doesNotContain("比的是引用地址");
    }

    @Test
    @DisplayName("列表：options_json 是坏 JSON 时 hasOptions=false，且不影响整页返回")
    void listTreatsBadJsonAsNoOptions() {
        Page<InterviewQuestion> page = new Page<>(1, 10);
        page.setRecords(List.of(row(1L, "{bad", "B"), row(2L, OK_JSON, null)));
        page.setTotal(2);
        when(mapper.selectPage(any(), any())).thenReturn(page);

        QuestionPageView view = service.list(null, null, 1, 10);

        assertThat(view.getRecords()).extracting(QuestionView::isHasOptions).containsExactly(false, false);
    }

    // ---------------------------------------------------------------- 详情

    @Test
    @DisplayName("详情：返回解析后的 options 数组（长度 4、key A-D）+ correctOption")
    void detailReturnsParsedOptions() {
        when(mapper.selectById(1L)).thenReturn(row(1L, OK_JSON, "b"));

        QuestionDetailView detail = service.get(1L);

        assertThat(detail.getOptions()).hasSize(4);
        assertThat(detail.getOptions()).extracting(o -> o.getKey()).containsExactly("A", "B", "C", "D");
        assertThat(detail.getCorrectOption()).isEqualTo("B");
        // answer / analysis 原文照搬，不能被本单改动
        assertThat(detail.getAnswer()).isEqualTo("参考答案原文，不该出现在列表里");
        assertThat(detail.getAnalysis()).isEqualTo("解析原文，也不该出现在列表里");
        assertThat(detail.getQuestion()).isEqualTo("== 和 equals() 有什么区别？");
    }

    @Test
    @DisplayName("详情：坏 JSON 仍正常返回，options / correctOption 为 null（不许 500）")
    void detailSurvivesBadJson() {
        when(mapper.selectById(7L)).thenReturn(row(7L, "{bad", "B"));

        QuestionDetailView detail = service.get(7L);

        assertThat(detail.getId()).isEqualTo(7L);
        assertThat(detail.getOptions()).isNull();
        assertThat(detail.getCorrectOption()).isNull();
        assertThat(detail.getAnswer()).isNotBlank();
    }

    @Test
    @DisplayName("详情：有选项但 correct_option 为空 → 按无选项处理（判不了对错就不装选择题）")
    void detailWithoutCorrectOptionFallsBack() {
        when(mapper.selectById(8L)).thenReturn(row(8L, OK_JSON, null));

        QuestionDetailView detail = service.get(8L);

        assertThat(detail.getOptions()).isNull();
        assertThat(detail.getCorrectOption()).isNull();
    }

    @Test
    @DisplayName("详情：id 不存在仍抛 IllegalArgumentException（保持原有 400 口径）")
    void detailThrowsWhenMissing() {
        when(mapper.selectById(999L)).thenReturn(null);

        assertThatThrownBy(() -> service.get(999L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("题目不存在");
    }
}
