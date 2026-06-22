package com.smartrecruit.resume.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("resume")
public class Resume {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("user_id")
    private Long userId;

    @TableField("version")
    private Integer version;

    @TableField("file_url")
    private String fileUrl;

    @TableField("parse_status")
    private Integer parseStatus;

    @TableField("full_name")
    private String fullName;

    @TableField("email")
    private String email;

    @TableField("phone")
    private String phone;

    @TableField("summary")
    private String summary;

    @TableField("expected_city")
    private String expectedCity;

    @TableField("expected_salary")
    private String expectedSalary;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}