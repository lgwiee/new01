package com.smartrecruit.resume.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 简历教育经历，对应 resume_education 表。
 */
@Data
@TableName("resume_education")
public class ResumeEducation {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("resume_id")
    private Long resumeId;

    @TableField("school_name")
    private String schoolName;

    /** 学历，如 本科、硕士 */
    private String degree;

    /** 专业 */
    private String major;

    /** 起止时间，原文字符串，如 2018.09-2022.06 */
    private String duration;

    private String description;
}
