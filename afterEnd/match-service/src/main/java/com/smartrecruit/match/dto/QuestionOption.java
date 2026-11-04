package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * 一个选择题选项（T169）。
 *
 * <p>这是**接口契约的一部分**：前端拿到的 {@code options} 是对象数组
 * {@code [{"key":"A","text":"..."}]}，不是数据库里那段原始 JSON 字符串。
 * 理由很实际 —— 让前端自己 JSON.parse 一次，解析失败的兜底逻辑就得在
 * "后端 + 前端"两处各写一份，两处迟早会不一致。
 */
@Data
public class QuestionOption {

    /** 选项 key：A / B / C / D。 */
    private String key;

    /** 选项正文（种子里限制 10~120 字）。 */
    private String text;
}
