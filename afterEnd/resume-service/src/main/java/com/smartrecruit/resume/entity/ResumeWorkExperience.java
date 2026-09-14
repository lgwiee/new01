package com.smartrecruit.resume.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 简历工作经历，对应 resume_work_experience 表。
 */
@Data
@TableName("resume_work_experience")
public class ResumeWorkExperience {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("resume_id")
    private Long resumeId;

    @TableField("company_name")
    private String companyName;

    /** 岗位 */
    private String position;

    /** 起止时间，原文字符串，如 2022.07-至今 */
    private String duration;

    /** 工作内容/业绩描述 */
    private String description;
}
