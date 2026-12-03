package com.smartrecruit.match.controller;

import com.smartrecruit.common.enums.QuestionDifficulty;
import com.smartrecruit.common.enums.QuestionDirection;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.dto.QuestionDetailView;
import com.smartrecruit.match.dto.QuestionPageView;
import com.smartrecruit.match.dto.QuestionPickView;
import com.smartrecruit.match.dto.QuestionView;
import com.smartrecruit.match.service.QuestionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 面试题库接口（T67 §B）。
 *
 * <p><b>为什么要求登录</b>：题库本身不含任何用户数据，技术上完全可以开放。
 * 但本项目正处在"收敛暴露面"的阶段（T51 关掉网关自动路由、T62/T65 收紧各端点），
 * 此时新增一个**匿名可访问**的端点，等于自己开一个新口子 —— 所以这里与其它业务端点
 * 保持一致：一律要求登录（未登录 401）。代价只是演示前先登个录，很小。
 *
 * <p><b>全部只读</b>：没有 POST/PUT/DELETE。题库是随仓库走的静态种子
 * （{@code afterEnd/sql/e2_interview_question.sql}），改题就改那个文件并重跑，
 * 于是"题库的每次变化"都留在 git 历史里。
 *
 * <p><b>不调任何 AI 接口</b>：答案与解析都是种子里手写的，接口只做查询，
 * 不消耗任何额度（项目红线："不拿付费额度跑验收/演示"）。
 */
@Slf4j
@RestController
@RequestMapping("/api/question")
@RequiredArgsConstructor
public class QuestionController {

    private final QuestionService questionService;

    /**
     * 题目列表（分页 + 可按方向/难度筛选）。
     *
     * <p>返回的每一条**不含答案**（见 {@code QuestionView}）：列表只负责"挑一道题"，
     * 点开的那道走 {@link #get(Long)} 取答案与解析。
     *
     * @param direction  方向码或中文标签，可空
     * @param difficulty 难度码或中文标签，可空
     * @param page       页码，从 1 开始，默认 1
     * @param size       每页条数，默认 10、上限 50
     */
    @GetMapping
    public Result<QuestionPageView> list(
            @RequestParam(value = "direction", required = false) String direction,
            @RequestParam(value = "difficulty", required = false) String difficulty,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "10") int size,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        return Result.success(questionService.list(direction, difficulty, page, size));
    }

    // ==================== T214 P1-6：按技能抽题 ====================

    /** 抽题默认条数（与 MCP Server 的 question_pick 工具一致）。 */
    private static final int DEFAULT_PICK_COUNT = 5;

    /** 抽题上限，防止一次把整库拉走。 */
    private static final int MAX_PICK_COUNT = 20;

    /**
     * 按标签关键词 / 方向抽题（岗位详情「相关面试题」用）。
     *
     * <p><b>为什么是独立端点而不是复用 list</b>：list 是分页接口，标签关键词匹配
     * （tags 或题干包含）不是它的筛选维度；把它塞进 list 会改变既有接口的语义。
     * 这里单独开一个只读端点，{@code /api/question} 的行为一个字不动。
     *
     * <p><b>为什么走内存过滤、不写新 SQL</b>：题库是随仓库走的静态种子，当前 47 题，
     * 一次 list 全取（size=50 &gt; 47）在内存里筛足够快，且 avoids 为 47 行数据
     * 新增一条 SQL + Mapper 方法 + 单测 mock 面 —— 收益远小于代价。
     *
     * <p>过滤规则与 MCP Server 的 {@code tool_question_pick} 逐条对齐：
     * tag 不区分大小写、命中 tags 或题干任一即可；direction 精确匹配（忽略大小写）；
     * 两者都给时是「与」关系。count 默认 5，收敛到 1~20。
     */
    @GetMapping("/pick")
    public Result<QuestionPickView> pick(
            @RequestParam(value = "tag", required = false) String tag,
            @RequestParam(value = "direction", required = false) String direction,
            @RequestParam(value = "count", defaultValue = "5") int count,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        // size=50 一次取全（题库 47 题，MAX_PAGE_SIZE=50）；不传 direction/difficulty 避免
        // 把这些筛选维度偷偷带进来 —— 本接口的筛选口径由 tag + direction 两个参数决定。
        QuestionPageView page = questionService.list(null, null, 1, 50);
        return Result.success(pickFrom(page, tag, direction, count));
    }

    /**
     * 纯过滤函数：从全量题库视图里按 tag / direction / count 抽出结果。
     *
     * <p>刻意做成包级可见的静态方法，让单测可以**不连数据库、不造 JWT、不起 Spring**
     * 直接对拍过滤口径（tag 大小写、题干命中、direction 精确匹配、count 截断）。
     */
    static QuestionPickView pickFrom(QuestionPageView page, String tag, String direction, int count) {
        QuestionPickView view = new QuestionPickView();
        List<QuestionPickView.QuestionPickItem> items = new ArrayList<>();

        long total = page == null ? 0 : page.getTotal();
        List<QuestionView> records = page == null ? null : page.getRecords();

        String tagKey = tag == null ? "" : tag.trim().toLowerCase(Locale.ROOT);
        String dirKey = direction == null ? "" : direction.trim().toUpperCase(Locale.ROOT);
        int limit = count <= 0 ? DEFAULT_PICK_COUNT : Math.min(count, MAX_PICK_COUNT);

        if (records != null) {
            for (QuestionView q : records) {
                // tag：tags 或题干包含即可（都不区分大小写）
                if (!tagKey.isEmpty()) {
                    String inTags = q.getTags() == null ? "" : q.getTags().toLowerCase(Locale.ROOT);
                    String inQuestion = q.getQuestion() == null ? "" : q.getQuestion().toLowerCase(Locale.ROOT);
                    if (!inTags.contains(tagKey) && !inQuestion.contains(tagKey)) {
                        continue;
                    }
                }
                // direction：精确匹配码（库里存的是 JAVA_BASIC / DATABASE 等 code）
                if (!dirKey.isEmpty()) {
                    String code = q.getDirection() == null ? "" : q.getDirection().trim().toUpperCase(Locale.ROOT);
                    if (!dirKey.equals(code)) {
                        continue;
                    }
                }
                items.add(toPickItem(q));
                if (items.size() >= limit) {
                    break;
                }
            }
        }

        view.setItems(items);
        view.setMatched(items.size());
        view.setTotal(total);
        return view;
    }

    /** QuestionView → 抽题项；方向/难度用服务层已翻译好的中文标签，回退到原始码。 */
    private static QuestionPickView.QuestionPickItem toPickItem(QuestionView q) {
        QuestionPickView.QuestionPickItem item = new QuestionPickView.QuestionPickItem();
        item.setId(q.getId());
        item.setQuestion(q.getQuestion());
        item.setDirection(q.getDirectionLabel() != null ? q.getDirectionLabel() : q.getDirection());
        item.setDifficulty(q.getDifficultyLabel() != null ? q.getDifficultyLabel() : q.getDifficulty());
        item.setTags(q.getTags());
        item.setHasOptions(q.isHasOptions());
        return item;
    }

    /**
     * 字典：四个方向 + 三个难度。
     *
     * <p>放在 {@code /{id}} 之前只是阅读顺序，不靠这个避免路由冲突 ——
     * Spring 对字面量路径的优先级本来就高于路径变量，两者不会互相抢占。
     */
    @GetMapping("/options")
    public Result<Map<String, Object>> options(
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return TokenAuth.unauthorized();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("directions", QuestionDirection.options());
        data.put("difficulties", QuestionDifficulty.options());
        return Result.success(data);
    }

    /**
     * 单题详情：题干 + 参考答案 + 解析 +（T169）A/B/C/D 选项。
     *
     * <p>返回体里 {@code options} 是**解析后的对象数组**，不是库里的原始 JSON 字符串；
     * 这题不是选择题（或选项数据坏了）时，{@code options} 与 {@code correctOption} 都是 null，
     * 前端据此退回"看题 → 展开答案"的老形态。
     *
     * <p>id 不存在时服务层抛 {@code IllegalArgumentException}，由项目统一的
     * {@link com.smartrecruit.common.exception.GlobalExceptionHandler}
     * 转成 {@code code=400 + "题目不存在：id=..."}（与投递、素材两个模块同一口径）。
     */
    @GetMapping("/{id}")
    public Result<QuestionDetailView> get(
            @PathVariable Long id,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long userId = TokenAuth.userId(authorization);
        if (userId == null) {
            return Result.error(ResultCode.UNAUTHORIZED.getCode(), ResultCode.UNAUTHORIZED.getMessage());
        }
        return Result.success(questionService.get(id));
    }
}
