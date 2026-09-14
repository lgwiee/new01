package com.smartrecruit.match.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 一条经历素材（T16/P3，表 {@code interview_story}）。
 *
 * <p>字段就是 STAR：{@link #situation} / {@link #task} / {@link #action} / {@link #result}，
 * 外加 {@link #reflection}（复盘）与 {@link #tags}。
 *
 * <p>定位是<b>面向在校生</b>的个人经历素材库：课程项目、实训、竞赛、实习、毕设本身。
 * 不是"面试故事库"——{@link #questionType} 记的是"这条素材能用来回答哪类问题"，
 * 而不是"这是第几次面试"。
 */
@Data
@TableName("interview_story")
public class InterviewStory {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("user_id")
    private Long userId;

    @TableField("title")
    private String title;

    /** 取值见 {@code StoryQuestionType} 的 6 个 code。 */
    @TableField("question_type")
    private String questionType;

    /** STAR - S：当时是什么背景。 */
    @TableField("situation")
    private String situation;

    /** STAR - T：你要解决什么问题、目标是什么。 */
    @TableField("task")
    private String task;

    /**
     * STAR - A：你**具体**做了什么。这是素材里最不能空的一项 ——
     * 空着就退化成"我参与了一个项目"，对回答没有任何帮助，所以服务层会强制它非空。
     */
    @TableField("action")
    private String action;

    /** STAR - R：可量化的产出。允许为空（在校项目常常没有硬指标），但鼓励写。 */
    @TableField("result")
    private String result;

    /** 复盘：重来一次会怎么改。 */
    @TableField("reflection")
    private String reflection;

    /** 标签，逗号分隔，如 {@code Java,微服务,团队协作}。 */
    @TableField("tags")
    private String tags;

    /**
     * 来源：{@code MANUAL} = 用户手写；{@code AI_DRAFT} = AI 生成的草稿经用户确认后采纳。
     *
     * <p>它和 {@link #confirmedAt} 一起让"这条是我写的还是 AI 编的"永久可追溯 ——
     * 需求书要求"不许自动编造经历"，那么系统就必须能证明自己没有照单全收 AI 的输出。
     */
    @TableField("origin")
    private String origin;

    /** AI 草稿取材自哪份简历（{@code resume.id}）；手写为 null。 */
    @TableField("source_resume_id")
    private Long sourceResumeId;

    /** 用户确认入库的时刻。本表**不存在**未经确认的行。 */
    @TableField("confirmed_at")
    private LocalDateTime confirmedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;

    /**
     * {@link #questionType} 的中文标签，<b>不是数据库列</b>。
     *
     * <p>由服务层用 {@code StoryQuestionType} 填好后再下发，前端不需要自己维护
     * "码 → 中文"的映射表；映射只有一处，就不会出现前端写的标签和后端不一致的情况。
     * {@code exist = false} 让 MyBatis-Plus 在增删改查里忽略它。
     */
    @TableField(exist = false)
    private String questionTypeLabel;
}
