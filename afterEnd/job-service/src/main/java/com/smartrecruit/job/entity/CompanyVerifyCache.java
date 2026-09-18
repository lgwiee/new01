package com.smartrecruit.job.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * T29 工商主体核验缓存行。
 *
 * <p><b>为什么要有这张表（答辩必问）：</b>
 * 天眼AI 是按调用消耗额度的。用户点一次"用天眼AI核验"，背后是 2 次 CLI 调用
 * （锚定 + 登记）。同一家公司在库里可能挂了 5 个岗位，如果每个岗位各查一遍，
 * 就是 10 次调用换回同一份数据 —— 纯浪费。所以核验结果按 {@code company_name}
 * 落库，{@code UNIQUE KEY} 保证同一公司<b>永不重复查</b>。
 *
 * <p>字段刻意只留"结论需要的"，不落完整原始响应：一次登记响应几 KB，
 * 264 条全落盘体积没意义。{@code rawExcerpt} 是给人复核的片段，不是备份。
 */
@Data
@TableName("company_verify_cache")
public class CompanyVerifyCache {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 库内公司名（原样）。核验的唯一锚点，也是 UNIQUE 键。 */
    @TableField("company_name")
    private String companyName;

    /** 锚定到的工商全名。库内存的是简称，这个才是能查登记的完整名。 */
    @TableField("matched_name")
    private String matchedName;

    @TableField("credit_code")
    private String creditCode;

    @TableField("reg_status")
    private String regStatus;

    @TableField("staff_num_range")
    private String staffNumRange;

    @TableField("business_scope_excerpt")
    private String businessScopeExcerpt;

    @TableField("legal_person")
    private String legalPerson;

    @TableField("established_at")
    private String establishedAt;

    @TableField("reg_capital")
    private String regCapital;

    /**
     * 结论码，取值见 {@code CompanyVerifyConstants.STATUS_*}。
     *
     * <p>注意它不是"查没查到"：{@code NOT_FOUND}（工商库里没这家）与
     * {@code UNKNOWN}（我们没查成）必须分开 —— 前者是对方的事实，后者是我们的故障。
     */
    @TableField("status")
    private String status;

    @TableField("source")
    private String source;

    /** 锚定时命中的候选家数。>1 时结论要标注"候选不唯一"。 */
    @TableField("candidate_count")
    private Integer candidateCount;

    /** 选中该主体的理由。可独立复核，不能是"程序选的"。 */
    @TableField("match_reason")
    private String matchReason;

    /** 命中的牌照关键词，如 {@code 职业中介活动,劳务派遣服务}。 */
    @TableField("staffing_terms")
    private String staffingTerms;

    /** 给用户看的一句话说明。额度报错原文转述放这里。 */
    @TableField("note")
    private String note;

    /** 原始响应摘录，仅供人工复核。 */
    @TableField("raw_excerpt")
    private String rawExcerpt;

    @TableField("checked_at")
    private LocalDateTime checkedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
