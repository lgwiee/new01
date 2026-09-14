package com.smartrecruit.match.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.enums.StoryQuestionType;
import com.smartrecruit.match.dto.ResumeFact;
import com.smartrecruit.match.dto.StoryDraftItem;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 经历素材草稿的提示词与结果解析（T16/P3）。
 *
 * <p><b>这个类唯一不可让步的约束：模型只许"重排"，不许"新增"。</b>
 * 简历里写了什么就只能用它；缺的部分必须留 {@link #PLACEHOLDER}，由用户自己补。
 * 理由很直白：素材库的用途是面试时被追问"你当时到底做了什么"，
 * 编出来的经历第一次被追问就会崩，而且崩的是用户自己。
 *
 * <p>所以提示词里给的是**硬规则 + 反例**，解析时还会把带占位标记的字段挑出来
 * 放进 {@code placeholders} 提醒用户 —— 光靠"提示词里写了不许编"是不够的，
 * 还得让"编没编"在响应里看得见。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StoryDraftAssistant {

    /** 模型在"没有事实依据"处必须写这个标记，服务层据此回填 placeholders。 */
    public static final String PLACEHOLDER = "<待补充>";

    /** 草稿条数上限：一次给太多，用户不会认真改，反而更容易照单全收。 */
    public static final int MAX_DRAFTS = 5;

    /** 单条简历经历截断长度，防止把整份简历灌进 prompt。 */
    private static final int FACT_LIMIT = 600;

    public static final int DRAFT_MAX_TOKENS = 1600;

    private final ObjectMapper objectMapper;

    public String systemPrompt() {
        return """
                你是一个帮助**在校生**整理求职经历的助手。用户会给你他简历里已有的经历原文，
                你要把这些原文按 STAR 结构重排成「经历素材」。

                绝对铁律（违反即视为任务失败）：
                1. 你只能用用户给你的原文里**已经出现**的事实。公司名、学校名、时间、职位、
                   技术栈、数字指标 —— 一律不许新增、不许推断、不许"合理想象"。
                2. 凡是原文没有、但你判断这个位置应该有内容的地方，**必须**写「<待补充>」，
                   一个字都不要自己编。宁可有留空，也不许编造。
                3. 不许把"参与/了解"升级成"负责/主导"。原文说参与就是参与。
                4. 结果（result）没有可量化数据时写「<待补充>」，不要编百分比或数字。
                5. 语言朴实、第一人称、面向在校生（课程项目、实训、竞赛、毕设都很正常）。
                6. 只输出 JSON 数组，不要输出任何解释文字、不要用 Markdown 代码块以外的包装。

                输出格式（数组，每条一个素材）：
                [
                  {
                    "title": "素材标题，如「毕设：岗位筛选与推荐系统」",
                    "questionType": "PROJECT / COMPETITION / INTERNSHIP / TEAMWORK / PROBLEM_SOLVING / GROWTH 之一",
                    "situation": "情境：当时是什么背景",
                    "task": "任务：你要解决什么问题",
                    "action": "行动：你具体做了什么（要具体，不要写「参与了项目」）",
                    "result": "结果：可量化的产出，没有就写「<待补充>」",
                    "reflection": "复盘：重来一次会怎么改",
                    "tags": "逗号分隔的标签，如 Java,微服务,团队协作"
                  }
                ]

                最多输出 %d 条。如果原文信息太少、拆不出一个有内容的素材，就少输出几条，
                不要为了凑数把同一段经历拆成好几条。
                """.formatted(MAX_DRAFTS);
    }

    /** 把简历里的经历拼成给模型看的用户消息。 */
    public String userPrompt(String resumeSummary, List<ResumeFact> facts, StoryQuestionType focus) {
        StringBuilder sb = new StringBuilder();
        sb.append("以下是这位同学简历里已有的经历原文（这是你唯一可用的事实来源）：\n");
        int index = 1;
        for (ResumeFact fact : facts) {
            String line = fact.toPromptLine();
            if (line.isBlank()) {
                continue;
            }
            sb.append(index++).append(". ")
                    .append(line.length() <= FACT_LIMIT ? line : line.substring(0, FACT_LIMIT) + "…")
                    .append('\n');
        }
        if (index == 1) {
            sb.append("（简历里没有可用的经历原文）\n");
        }
        if (resumeSummary != null && !resumeSummary.isBlank()) {
            sb.append("\n简历自我评价（可作背景，同样不许扩写）：\n")
                    .append(resumeSummary.trim().length() <= FACT_LIMIT
                            ? resumeSummary.trim()
                            : resumeSummary.trim().substring(0, FACT_LIMIT) + "…")
                    .append('\n');
        }
        if (focus != null) {
            sb.append("\n这次请重点整理成「").append(focus.getLabel()).append("」")
                    .append("（questionType = ").append(focus.getCode()).append("）这一类。\n");
        }
        sb.append("\n请按系统消息里的格式和要求输出 JSON 数组。");
        return sb.toString();
    }

    /**
     * 解析模型输出。
     *
     * <p>解析失败不抛异常：返回空列表，调用方按"AI 没给出可用草稿"降级处理。
     * 编造的判据不在解析阶段做（做不了），而是靠 placeholders 把"有留空"暴露出来。
     */
    public List<StoryDraftItem> parse(String content, Long sourceResumeId) {
        List<StoryDraftItem> items = new ArrayList<>();
        if (content == null || content.isBlank()) {
            return items;
        }
        String json = stripCodeFence(content);
        // 模型可能返回 {"drafts":[...]}，也可能直接返回 [...]，两种都认。
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode array = root;
            if (root.has("drafts") && root.path("drafts").isArray()) {
                array = root.path("drafts");
            } else if (root.has("stories") && root.path("stories").isArray()) {
                array = root.path("stories");
            }
            if (!array.isArray()) {
                log.warn("素材草稿的 AI 返回不是数组，已忽略；原文长度={}", content.length());
                return items;
            }
            for (JsonNode node : array) {
                if (items.size() >= MAX_DRAFTS) {
                    break;
                }
                StoryDraftItem item = toItem(node);
                if (item != null) {
                    items.add(item);
                }
            }
        } catch (Exception e) {
            log.warn("素材草稿的 AI 返回不是合法 JSON，已忽略该次结果", e);
        }
        return items;
    }

    private StoryDraftItem toItem(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        StoryDraftItem item = new StoryDraftItem();
        item.setTitle(text(node, "title"));
        item.setSituation(text(node, "situation"));
        item.setTask(text(node, "task"));
        item.setAction(text(node, "action"));
        item.setResult(text(node, "result"));
        item.setReflection(text(node, "reflection"));
        item.setTags(text(node, "tags"));

        // 类型只认 6 个码；模型给了中文标签也认；认不出来就回落到"项目经历"，
        // 因为在校生的素材绝大多数是项目，而不是让整条草稿作废。
        String rawType = text(node, "questionType");
        StoryQuestionType type = StoryQuestionType.of(rawType);
        if (type == null) {
            type = StoryQuestionType.PROJECT;
        }
        item.setQuestionType(type.getCode());
        item.setQuestionTypeLabel(type.getLabel());

        if (item.getTitle() == null || item.getTitle().isBlank()) {
            item.setTitle(type.getLabel() + "素材（待你命名）");
        }
        item.setPlaceholders(findPlaceholders(item));
        return item;
    }

    /** 找出哪些字段还带着"<待补充>"标记 —— 这些必须由用户自己补完才谈得上真实。 */
    private List<String> findPlaceholders(StoryDraftItem item) {
        List<String> fields = new ArrayList<>();
        collectIfPlaceholder(fields, "situation", item.getSituation());
        collectIfPlaceholder(fields, "task", item.getTask());
        collectIfPlaceholder(fields, "action", item.getAction());
        collectIfPlaceholder(fields, "result", item.getResult());
        collectIfPlaceholder(fields, "reflection", item.getReflection());
        return fields;
    }

    private static void collectIfPlaceholder(List<String> fields, String name, String value) {
        if (value == null || value.isBlank() || value.contains(PLACEHOLDER)) {
            fields.add(name);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        String s = value.asText(null);
        return s == null ? null : s.trim();
    }

    /** 模型偶尔会用 ```json 代码块包裹，剥掉。与 MatchExplainAssistant 同一处理方式。 */
    static String stripCodeFence(String content) {
        String s = content.trim();
        if (s.startsWith("```")) {
            int firstNewline = s.indexOf('\n');
            int lastFence = s.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return s.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return s;
    }
}
