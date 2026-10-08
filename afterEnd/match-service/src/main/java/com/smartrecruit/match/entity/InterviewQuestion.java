package com.smartrecruit.match.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 面试题库的一行（T67 §B，表 {@code interview_question}）。
 *
 * <p>这张表是**只读资料**：业务代码里没有任何写入口，数据只由
 * {@code afterEnd/e2_interview_question.sql} 这个随仓库走的种子脚本灌入。
 * 这样做的理由见该脚本头部 —— 题目手写、可 review、可版本控制、零 AI 额度。
 *
 * <p>{@link #direction} 与 {@link #difficulty} 在库里是英文码，
 * <b>不要</b>在这里写中文常量：合法取值由
 * {@code com.smartrecruit.common.enums.QuestionDirection} /
 * {@code QuestionDifficulty} 统一收口。
 */
@Data
@TableName("interview_question")
public class InterviewQuestion {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 方向码，取值见 {@code QuestionDirection} 的 4 个 code。 */
    @TableField("direction")
    private String direction;

    /** 难度码，取值见 {@code QuestionDifficulty} 的 3 个 code。 */
    @TableField("difficulty")
    private String difficulty;

    @TableField("question")
    private String question;

    /** 参考答案要点。多条要点用换行分段（种子里写 {@code \n}）。 */
    @TableField("answer")
    private String answer;

    /** 解析：面试官想听什么 / 常见踩坑。 */
    @TableField("analysis")
    private String analysis;

    /** 标签，逗号分隔。 */
    @TableField("tags")
    private String tags;

    @TableField("created_at")
    private LocalDateTime createdAt;
}
