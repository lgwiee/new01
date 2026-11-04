package com.smartrecruit.match.support;

import com.smartrecruit.match.dto.QuestionOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * T169：选项解析的边界用例。
 *
 * <p>这一层的核心承诺是「**坏数据只降级、不抛异常**」，所以每个非法输入都同时断言
 * 两件事：返回空列表、且调用没有抛异常。
 */
class QuestionOptionsTest {

    private static final String OK = "[{\"key\":\"A\",\"text\":\"第一项内容够十个字了\"},"
            + "{\"key\":\"B\",\"text\":\"第二项内容够十个字了\"},"
            + "{\"key\":\"C\",\"text\":\"第三项内容够十个字了\"},"
            + "{\"key\":\"D\",\"text\":\"第四项内容够十个字了\"}]";

    @Test
    @DisplayName("合法 JSON：解析出 4 项，按 A→D 排序")
    void parsesFourOptionsInOrder() {
        // 顺序故意打乱，验证输出一定被重排成 A/B/C/D
        String shuffled = "[{\"key\":\"C\",\"text\":\"第三项内容够十个字了\"},"
                + "{\"key\":\"A\",\"text\":\"第一项内容够十个字了\"},"
                + "{\"key\":\"D\",\"text\":\"第四项内容够十个字了\"},"
                + "{\"key\":\"B\",\"text\":\"第二项内容够十个字了\"}]";
        List<QuestionOption> options = QuestionOptions.parse(shuffled);

        assertThat(options).hasSize(4);
        assertThat(options).extracting(QuestionOption::getKey).containsExactly("A", "B", "C", "D");
        assertThat(options.get(0).getText()).isEqualTo("第一项内容够十个字了");
    }

    @Test
    @DisplayName("null / 空串 / 纯空白：当作无选项，不抛异常（这是必须允许的状态）")
    void treatsBlankAsNoOptions() {
        assertThat(QuestionOptions.parse(null)).isEmpty();
        assertThat(QuestionOptions.parse("")).isEmpty();
        assertThat(QuestionOptions.parse("   ")).isEmpty();
    }

    @Test
    @DisplayName("坏 JSON（{bad）：当作无选项，不抛异常")
    void badJsonDegradesInsteadOfThrowing() {
        assertThatCode(() -> assertThat(QuestionOptions.parse("{bad")).isEmpty())
                .doesNotThrowAnyException();
        assertThat(QuestionOptions.parse("[{\"key\":\"A\",")).isEmpty();
        assertThat(QuestionOptions.parse("{\"key\":\"A\"}")).isEmpty();
    }

    @Test
    @DisplayName("项数不是 4：当作无选项")
    void rejectsWrongCount() {
        assertThat(QuestionOptions.parse("[{\"key\":\"A\",\"text\":\"只有一项也要有十个字\"}]")).isEmpty();
        String five = "[{\"key\":\"A\",\"text\":\"第一项内容够十个字了\"},"
                + "{\"key\":\"B\",\"text\":\"第二项内容够十个字了\"},"
                + "{\"key\":\"C\",\"text\":\"第三项内容够十个字了\"},"
                + "{\"key\":\"D\",\"text\":\"第四项内容够十个字了\"},"
                + "{\"key\":\"E\",\"text\":\"第五项内容够十个字了\"}]";
        assertThat(QuestionOptions.parse(five)).isEmpty();
    }

    @Test
    @DisplayName("key 重复 / 缺失：当作无选项")
    void rejectsDuplicateOrMissingKey() {
        String duplicated = "[{\"key\":\"A\",\"text\":\"第一项内容够十个字了\"},"
                + "{\"key\":\"A\",\"text\":\"又是 A，重复了但长度够\"},"
                + "{\"key\":\"C\",\"text\":\"第三项内容够十个字了\"},"
                + "{\"key\":\"D\",\"text\":\"第四项内容够十个字了\"}]";
        assertThat(QuestionOptions.parse(duplicated)).isEmpty();

        String missingD = "[{\"key\":\"A\",\"text\":\"第一项内容够十个字了\"},"
                + "{\"key\":\"B\",\"text\":\"第二项内容够十个字了\"},"
                + "{\"key\":\"C\",\"text\":\"第三项内容够十个字了\"},"
                + "{\"key\":\"X\",\"text\":\"第四项写成了 X，长度也够\"}]";
        assertThat(QuestionOptions.parse(missingD)).isEmpty();
    }

    @Test
    @DisplayName("选项文本为空：当作无选项（点一个空选项判对错没有意义）")
    void rejectsBlankText() {
        String blank = "[{\"key\":\"A\",\"text\":\"第一项内容够十个字了\"},"
                + "{\"key\":\"B\",\"text\":\"\"},"
                + "{\"key\":\"C\",\"text\":\"第三项内容够十个字了\"},"
                + "{\"key\":\"D\",\"text\":\"第四项内容够十个字了\"}]";
        assertThat(QuestionOptions.parse(blank)).isEmpty();
    }

    @Test
    @DisplayName("多出未知字段不影响解析（将来种子里加 tip 之类不该让全库退化）")
    void toleratesUnknownField() {
        String withExtra = "[{\"key\":\"A\",\"text\":\"第一项内容够十个字了\",\"tip\":\"x\"},"
                + "{\"key\":\"B\",\"text\":\"第二项内容够十个字了\",\"tip\":\"x\"},"
                + "{\"key\":\"C\",\"text\":\"第三项内容够十个字了\",\"tip\":\"x\"},"
                + "{\"key\":\"D\",\"text\":\"第四项内容够十个字了\",\"tip\":\"x\"}]";
        assertThat(QuestionOptions.parse(withExtra)).hasSize(4);
    }

    @Test
    @DisplayName("correctOption 只认 A/B/C/D（大小写不敏感），其它一律非法")
    void validatesCorrectOption() {
        assertThat(QuestionOptions.normalizeCorrectOption("A")).isEqualTo("A");
        assertThat(QuestionOptions.normalizeCorrectOption(" b ")).isEqualTo("B");
        assertThat(QuestionOptions.isValidCorrectOption("D")).isTrue();

        assertThat(QuestionOptions.isValidCorrectOption(null)).isFalse();
        assertThat(QuestionOptions.isValidCorrectOption("")).isFalse();
        assertThat(QuestionOptions.isValidCorrectOption("E")).isFalse();
        assertThat(QuestionOptions.isValidCorrectOption("AB")).isFalse();
    }

    @Test
    @DisplayName("isChoiceQuestion：选项合法 + 正确答案合法，两个条件缺一不可")
    void isChoiceQuestionNeedsBoth() {
        assertThat(QuestionOptions.isChoiceQuestion(OK, "C")).isTrue();
        assertThat(QuestionOptions.isChoiceQuestion(OK, null)).isFalse();
        assertThat(QuestionOptions.isChoiceQuestion(OK, "Z")).isFalse();
        assertThat(QuestionOptions.isChoiceQuestion(null, "A")).isFalse();
        assertThat(QuestionOptions.isChoiceQuestion("{bad", "A")).isFalse();
    }
}
