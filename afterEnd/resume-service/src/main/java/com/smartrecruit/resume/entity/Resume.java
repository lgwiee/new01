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

    /** 解析失败原因，解析成功时为 null。让前端能区分"文件坏了"和"AI 服务不可用"。 */
    @TableField("error_message")
    private String errorMessage;

    /**
     * 失败原因的**机器可读**码（T105），如 {@code RESUME_NOT_RECOGNIZED}。
     *
     * <p>不落库：库里只有一列 {@code error_message}，存的是 {@code 码|人话}；
     * 对外返回前由 Controller 拆成两半（见 {@code ResumeErrorCodes}）。
     * 这样前端判"是不是传错了文件"只比一个常量，不必去解析人话文案 ——
     * 文案随时可能改措辞，改一次就会把前端判据改坏。
     */
    @TableField(exist = false)
    private String errorCode;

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