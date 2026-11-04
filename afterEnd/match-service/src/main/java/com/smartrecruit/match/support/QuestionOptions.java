package com.smartrecruit.match.support;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.match.dto.QuestionOption;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;

/**
 * 题库选项的解析与校验（T169）。
 *
 * <p><b>唯一职责：把 {@code options_json} 这段库里的字符串变成一个"敢直接下发"的选项列表。</b>
 * 判定口径全项目只在这里写一次，列表的 {@code hasOptions} 与详情的 {@code options}
 * 用的是同一段逻辑 —— 否则会出现"列表说有选项、点进去什么都没有"这种自相矛盾的界面。
 *
 * <p>三条硬规则（任一条不满足 → 当作"无选项"，绝不抛异常）：
 * <ol>
 *   <li>能解析成数组，且恰好 <b>4</b> 项；</li>
 *   <li>4 个 key 必须 <b>A/B/C/D 各出现一次</b>，text 非空；</li>
 *   <li>{@code correct_option} 必须是 A/B/C/D 之一。</li>
 * </ol>
 *
 * <p><b>为什么坏数据不报错</b>：题库是手写种子，一段 JSON 写坏只该影响"这一道题退化成问答形态"，
 * 不该让整个详情接口 500、连带把用户正在做的其它题一起打断。所以这里全部降级 + warn 日志。
 */
@Slf4j
public final class QuestionOptions {

    /** 合法选项 key，顺序即前端展示顺序。 */
    public static final List<String> KEYS = List.of("A", "B", "C", "D");

    /**
     * 专用 ObjectMapper，不复用 Spring 的那个。
     *
     * <p>只读一个极小的结构（key/text 两个字符串），关掉"遇到未知字段就失败"是刻意的：
     * 将来种子里给选项加个 {@code tip} 之类的字段时，不该让线上所有题瞬间退化成无选项。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private QuestionOptions() {
    }

    /**
     * 解析选项。任何异常 / 结构不合法都返回**空列表**（永不返回 null，调用方不用判空）。
     *
     * @param optionsJson 库里的原始字符串，可为 null
     */
    public static List<QuestionOption> parse(String optionsJson) {
        if (optionsJson == null || optionsJson.isBlank()) {
            return List.of();
        }
        List<QuestionOption> parsed;
        try {
            parsed = MAPPER.readValue(optionsJson, new TypeReference<List<QuestionOption>>() {
            });
        } catch (Exception e) {
            // 坏 JSON 是"数据问题"不是"程序问题"：warn 一条就够，不往接口上抛。
            log.warn("[QuestionOptions] options_json 解析失败，按无选项处理：{}", abbreviate(optionsJson), e);
            return List.of();
        }
        if (parsed == null || parsed.size() != KEYS.size()) {
            return List.of();
        }

        // 按 A→D 的顺序重排并逐项校验：4 项里只要缺任意一个 key（等价于出现了 A/B/C/D
        // 之外的 key 或重复 key），这里就会命中 hit == null，直接判为不合法。
        List<QuestionOption> ordered = new ArrayList<>(KEYS.size());
        for (String key : KEYS) {
            QuestionOption hit = null;
            for (QuestionOption option : parsed) {
                if (option != null && key.equalsIgnoreCase(trim(option.getKey()))) {
                    hit = option;
                    break;
                }
            }
            if (hit == null || trim(hit.getText()).isEmpty()) {
                log.warn("[QuestionOptions] options_json 结构不合法（key 缺失或文本为空），按无选项处理：{}",
                        abbreviate(optionsJson));
                return List.of();
            }
            QuestionOption normalized = new QuestionOption();
            normalized.setKey(key);
            normalized.setText(trim(hit.getText()));
            ordered.add(normalized);
        }
        return ordered;
    }

    /** {@code correct_option} 是否合法（A/B/C/D，大小写不敏感）。 */
    public static boolean isValidCorrectOption(String raw) {
        String key = normalizeCorrectOption(raw);
        return key != null;
    }

    /** 规范化 {@code correct_option}：合法返回大写 key，其它（null / 空 / 别的字符）返回 null。 */
    public static String normalizeCorrectOption(String raw) {
        String key = trim(raw).toUpperCase();
        return KEYS.contains(key) ? key : null;
    }

    /**
     * 这道题能不能做选择题 = 选项合法 <b>且</b> 正确答案合法。
     *
     * <p>为什么把 correct_option 也算进来：只有选项没有答案的题，前端点哪个都判不了对错，
     * 展示出来只会让用户困惑。宁可退化成问答模式。
     */
    public static boolean isChoiceQuestion(String optionsJson, String correctOption) {
        return isValidCorrectOption(correctOption) && !parse(optionsJson).isEmpty();
    }

    private static String trim(String raw) {
        return raw == null ? "" : raw.trim();
    }

    /** 日志里别把整段选项 JSON 打出来，截个前缀足够定位是哪道题。 */
    private static String abbreviate(String raw) {
        return raw.length() <= 60 ? raw : raw.substring(0, 60) + "...";
    }
}
