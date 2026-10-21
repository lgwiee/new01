package com.smartrecruit.job.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 求职端列表项 VO（T91）。
 *
 * <p><b>为什么要有它</b>：{@code GET /api/job/list} 原先直接返回 {@code IPage<Job>} 全字段，
 * 而 {@code raw_text}（采集端原始平台 JSON，平均 2.6K 字符/条）在列表里完全用不到 ——
 * 实测 size=50 的响应 463KB，其中约三分之二是 rawText。
 * 前端 {@code JobList.vue} 的卡片只用轻字段 + T19/T23 计算字段，
 * 详情走 {@code /job/detail/{id}} 单独取（那边保留 rawText，投递链接要用）。
 *
 * <p><b>字段口径</b>（T91 需求书）：
 * <ul>
 *   <li>列表展示与筛选回显需要的业务列：全保留（含 description ——
 *       实测平均仅 54 字符/条，占响应不到 2%，裁它收益配不上"页面字段少一个"的风险）；</li>
 *   <li>{@code rawText}：<b>明确不含</b>，这是本 VO 存在的全部理由；</li>
 *   <li>{@code credibilityScore}：内部排序分，不对外（entity 注释也写明"仅内部调试用"），
 *       前端只认 {@code credibilityLevel}；</li>
 *   <li>T19 计算字段（employerType / employerTypeLabel / credibilityLevel）与
 *       T23 新鲜度（freshnessDays / freshnessLevel）：卡片徽标要用，必须带上；</li>
 *   <li>{@code updatedAt}：卡片不展示，筛选项也不回显，不带。</li>
 * </ul>
 *
 * <p>{@code adminList}（{@code /job/admin/list}）<b>不改</b>，仍返回 {@code IPage<Job>} ——
 * 管理端要看全字段（含 rawText 排查采集数据问题），瘦身只做求职端这一条。
 */
@Data
public class JobListItemVO {

    private Long id;

    /** 来源平台：boss / zhilian / liepin / user_submit。卡片上的来源角标用。 */
    private String source;

    /** 原帖链接。列表卡片当前不展示，保留给"快速投递"类后续功能与前端回显。 */
    private String sourceUrl;

    private String title;

    private String companyName;

    private String city;

    private String salaryRange;

    private String experienceRequired;

    private String educationRequired;

    private String industry;

    private String companyScale;

    private String welfare;

    /** 实测平均 54 字符/条，保留（见类注释）。 */
    private String description;

    private Integer status;

    private LocalDateTime publishedAt;

    private LocalDateTime createdAt;

    // ==================== T19 / T23 计算字段（JobServiceImpl#decorate 填充） ====================

    /** 招聘方身份：DIRECT / HEADHUNTER / STAFFING / OUTSOURCING / UNKNOWN */
    private String employerType;

    /** 招聘方身份中文标签，前端直接渲染。 */
    private String employerTypeLabel;

    /** 岗位可信度等级 L1–L5。 */
    private String credibilityLevel;

    /** 距采集时间的整天数（null = 采集时间未知）。 */
    private Integer freshnessDays;

    /** 新鲜度档位：FRESH / AGING / STALE / VERY_STALE / UNKNOWN */
    private String freshnessLevel;
}
