package com.smartrecruit.job.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("job")
public class Job {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("source")
    private String source;

    @TableField("source_url")
    private String sourceUrl;

    @TableField("title")
    private String title;

    @TableField("company_name")
    private String companyName;

    @TableField("city")
    private String city;

    @TableField("salary_range")
    private String salaryRange;

    @TableField("experience_required")
    private String experienceRequired;

    @TableField("education_required")
    private String educationRequired;

    @TableField("welfare")
    private String welfare;

    @TableField("description")
    private String description;

    @TableField("raw_text")
    private String rawText;

    @TableField("status")
    private Integer status;

    @TableField("published_at")
    private LocalDateTime publishedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}