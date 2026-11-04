package com.smartrecruit.match.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.common.enums.QuestionDifficulty;
import com.smartrecruit.common.enums.QuestionDirection;
import com.smartrecruit.match.dto.QuestionDetailView;
import com.smartrecruit.match.dto.QuestionOption;
import com.smartrecruit.match.dto.QuestionPageView;
import com.smartrecruit.match.dto.QuestionView;
import com.smartrecruit.match.entity.InterviewQuestion;
import com.smartrecruit.match.mapper.InterviewQuestionMapper;
import com.smartrecruit.match.service.QuestionService;
import com.smartrecruit.match.support.QuestionOptions;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 面试题库实现（T67 §B）。
 *
 * <p>三个刻意的决定：
 *
 * <ol>
 *   <li><b>筛选值必须在进 SQL 之前先被枚举解析。</b>库里存的是 {@code JAVA_BASIC} 这种码，
 *       如果直接把前端传来的字符串拼进 WHERE，一个拼错的值会静默变成"筛不到任何东西"，
 *       看起来跟"这个方向确实没题"一模一样 —— 所以认不出来的值直接拒绝（200 + code 400）。</li>
 *   <li><b>排序键只用码，不用中文标签。</b>{@code ORDER BY direction, id} 里出现的都是
 *       可比较的码；一旦写 {@code ORDER BY label} 就踩了连接层字符集的老坑（见建表脚本说明）。
 *       同一方向内按 id 升序（= 种子文件里的书写顺序），保证翻页结果可复现。</li>
 *   <li><b>分页交给数据库（{@code selectPage}），不在内存里切。</b>match-service 已注册
 *       {@code PaginationInnerInterceptor}，并且 job-service 的岗位列表就是同一写法
 *       （{@code JobServiceImpl.adminList}）—— 保持全项目一套分页姿势。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuestionServiceImpl implements QuestionService {

    /** 前端不传 size 时的默认每页条数。 */
    private static final int DEFAULT_PAGE_SIZE = 10;

    /**
     * 每页上限。
     *
     * <p>题库是静态种子（当前 47 题），一次全读走也不是不行，但接口不该允许"一句话把整库拉走"——
     * 留个上限，将来题库涨到千级时接口形状也不用改。
     */
    private static final int MAX_PAGE_SIZE = 50;

    private final InterviewQuestionMapper interviewQuestionMapper;

    @Override
    public QuestionPageView list(String direction, String difficulty, int page, int size) {
        QuestionDirection dir = parseDirection(direction);
        QuestionDifficulty diff = parseDifficulty(difficulty);

        long pageNo = page < 1 ? 1 : page;
        long pageSize = size <= 0 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);

        LambdaQueryWrapper<InterviewQuestion> wrapper = new LambdaQueryWrapper<>();
        // T169：只查列表真正用得上的列。answer / analysis 是 text，一页 10 条白读；
        // options_json 要读出来才能算 hasOptions，但它**不会进响应体**（见 QuestionView）。
        wrapper.select(InterviewQuestion::getId,
                InterviewQuestion::getDirection,
                InterviewQuestion::getDifficulty,
                InterviewQuestion::getQuestion,
                InterviewQuestion::getTags,
                InterviewQuestion::getOptionsJson,
                InterviewQuestion::getCorrectOption);
        // 注意传进来的是枚举解析后的 code，不是用户原始输入 —— 见类注释第 1 点。
        if (dir != null) {
            wrapper.eq(InterviewQuestion::getDirection, dir.getCode());
        }
        if (diff != null) {
            wrapper.eq(InterviewQuestion::getDifficulty, diff.getCode());
        }
        wrapper.orderByAsc(InterviewQuestion::getDirection)
                .orderByAsc(InterviewQuestion::getId);

        Page<InterviewQuestion> pageParam = new Page<>(pageNo, pageSize);
        Page<InterviewQuestion> result = interviewQuestionMapper.selectPage(pageParam, wrapper);

        QuestionPageView view = new QuestionPageView();
        view.setRecords(toViews(result.getRecords()));
        view.setTotal(result.getTotal());
        view.setPage(result.getCurrent());
        view.setSize(result.getSize());
        view.setPages(result.getPages());
        return view;
    }

    @Override
    public QuestionDetailView get(Long id) {
        InterviewQuestion question = id == null ? null : interviewQuestionMapper.selectById(id);
        if (question == null) {
            // 与项目既有做法一致：抛 IllegalArgumentException，由 GlobalExceptionHandler
            // 转成 code=400 + 这句原话。不要返回 null 让前端拿到一个空 data 猜原因。
            throw new IllegalArgumentException("题目不存在：id=" + id);
        }
        return toDetail(question);
    }

    // ============================ 内部工具 ============================

    /**
     * 解析方向筛选值。空 → null（不筛选）；认不出来 → 抛 IllegalArgumentException（400）。
     *
     * <p>之所以对"认不出来"这么严：筛选是用户显式表达的条件，悄悄忽略它等于给出一个
     * 与用户预期不同的结果集，而且这个错误在页面上看不出任何异常（只是"结果不对"）。
     */
    private static QuestionDirection parseDirection(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        QuestionDirection direction = QuestionDirection.of(raw);
        if (direction == null) {
            throw new IllegalArgumentException("方向筛选值不合法：" + raw
                    + "；合法取值：" + String.join(", ", QuestionDirection.codes()));
        }
        return direction;
    }

    /** 解析难度筛选值。语义同 {@link #parseDirection}。 */
    private static QuestionDifficulty parseDifficulty(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        QuestionDifficulty difficulty = QuestionDifficulty.of(raw);
        if (difficulty == null) {
            throw new IllegalArgumentException("难度筛选值不合法：" + raw
                    + "；合法取值：" + String.join(", ", QuestionDifficulty.codes()));
        }
        return difficulty;
    }

    /**
     * 实体 → 列表视图。这里**刻意不填 answer / analysis**（见 {@link QuestionView} 的说明）：
     * 屏蔽动作放在服务层这一处，接口层就不会有人不小心把答案顺手带出去。
     */
    private static List<QuestionView> toViews(List<InterviewQuestion> rows) {
        List<QuestionView> views = new ArrayList<>();
        if (rows == null) {
            return views;
        }
        for (InterviewQuestion row : rows) {
            views.add(toView(row));
        }
        return views;
    }

    private static QuestionView toView(InterviewQuestion row) {
        QuestionView view = new QuestionView();
        view.setId(row.getId());
        view.setDirection(row.getDirection());
        view.setDifficulty(row.getDifficulty());

        QuestionDirection direction = QuestionDirection.of(row.getDirection());
        view.setDirectionLabel(direction == null ? row.getDirection() : direction.getLabel());

        QuestionDifficulty difficulty = QuestionDifficulty.of(row.getDifficulty());
        view.setDifficultyLabel(difficulty == null ? row.getDifficulty() : difficulty.getLabel());

        view.setQuestion(row.getQuestion());
        view.setTags(row.getTags());
        // T169：只给"能不能做选择题"这一个布尔值，选项正文留给详情接口（理由见 QuestionView）。
        view.setHasOptions(QuestionOptions.isChoiceQuestion(row.getOptionsJson(), row.getCorrectOption()));
        return view;
    }

    /**
     * 实体 → 详情视图（T169）。
     *
     * <p>选项由 {@link QuestionOptions} 统一解析：坏 JSON、不是 4 项、key 不齐、correct_option 非法，
     * 都会让 {@code options} 保持 null，题目其余字段照常返回 —— **这条路径不允许抛异常**，
     * 否则一道题的数据问题会把整个抽屉打成错误页。
     */
    private static QuestionDetailView toDetail(InterviewQuestion row) {
        QuestionDetailView view = new QuestionDetailView();
        view.setId(row.getId());
        view.setDirection(row.getDirection());
        view.setDifficulty(row.getDifficulty());

        QuestionDirection direction = QuestionDirection.of(row.getDirection());
        view.setDirectionLabel(direction == null ? row.getDirection() : direction.getLabel());

        QuestionDifficulty difficulty = QuestionDifficulty.of(row.getDifficulty());
        view.setDifficultyLabel(difficulty == null ? row.getDifficulty() : difficulty.getLabel());

        view.setQuestion(row.getQuestion());
        view.setAnswer(row.getAnswer());
        view.setAnalysis(row.getAnalysis());
        view.setTags(row.getTags());

        List<QuestionOption> options = QuestionOptions.parse(row.getOptionsJson());
        String correctOption = QuestionOptions.normalizeCorrectOption(row.getCorrectOption());
        if (!options.isEmpty() && correctOption != null) {
            view.setOptions(options);
            view.setCorrectOption(correctOption);
        }
        return view;
    }
}
