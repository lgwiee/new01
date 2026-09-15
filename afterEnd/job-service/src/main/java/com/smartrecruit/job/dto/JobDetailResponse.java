package com.smartrecruit.job.dto;

import com.smartrecruit.job.credibility.CredibilitySignal;
import com.smartrecruit.job.employer.EmployerEvidence;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
public class JobDetailResponse {

    private Long id;
    private String source;
    private String sourceUrl;
    private String title;
    private String companyName;
    private String city;
    private String salaryRange;
    private String experienceRequired;
    private String educationRequired;
    private String welfare;
    private String description;
    private LocalDateTime publishedAt;
    private List<String> skills;

    /**
     * 行业。列已在 job 表建好，但采集端还没抓这一项，所以现在恒为 null —— 详见 {@code Job.industry}。
     */
    private String industry;

    /**
     * 公司规模。同上，恒为 null。
     */
    private String companyScale;

    // ==================== T19：招聘方身份 ====================

    /** DIRECT / HEADHUNTER / STAFFING / OUTSOURCING / UNKNOWN */
    private String employerType;

    /** 中文标签，如 猎头代招 */
    private String employerTypeLabel;

    /**
     * 身份判定的<b>全部</b>依据，每条都带 matchedText 原文引用。
     *
     * <p>为什么返回全部而不是只返回主依据：同一岗位可能同时命中"外包服务商清单"与
     * "标题含外包"，只给一条用户没法知道还有别的信号，也就没法判断我们是否漏判。
     */
    private List<EmployerEvidence> employerEvidence;

    /** 描述里解析出的招聘者职位（如 猎头顾问 / 人事经理）——身份判定的主要输入，必须让用户看见。 */
    private String recruiterTitle;

    /** 描述里解析出的融资阶段（如 未融资 / 已上市）。 */
    private String financingStage;

    // ==================== T19：岗位可信度 ====================

    /** L1–L5 */
    private String credibilityLevel;

    /** 等级中文文案，如 信号可疑 */
    private String credibilityLabel;

    /** 内部排序分 0–100 */
    private int credibilityScore;

    /** 命中的全部信号，每条带 matchedText 原文引用 */
    private List<CredibilitySignal> credibilitySignals;

    // ==================== T23/P0：数据新鲜度 ====================

    /**
     * 我们首次采集的时间。前端文案："首次采集 X"。
     *
     * <p>注意与上面的 {@code publishedAt} 区分：{@code publishedAt} 是<b>平台发布时间</b>
     * （BOSS 上挂出来的时间），它不代表数据有多新 —— 一条岗位可能 2025 年就发布了，
     * 我们 2026-09-15 才采到。前端文案必须是"平台发布于 X"，不能简写成"发布于"。
     */
    private LocalDateTime createdAt;

    /**
     * 我们最后一次写入/刷新的时间。前端文案："最近更新 X"。
     *
     * <p>这一列在 T23 之前从未被任何接口返回过 —— 也就是说"这条数据有多旧"
     * 用户在系统里完全看不到，只能去查数据库。
     */
    private LocalDateTime updatedAt;

    /** 距最近更新的整天数。两个时间都取不到时为 null（不填 0，见 FreshnessUtils）。 */
    private Integer freshnessDays;

    /** FRESH / AGING / STALE / VERY_STALE / UNKNOWN */
    private String freshnessLevel;

    /** 新鲜度档位中文文案，如 4-7天 */
    private String freshnessLabel;

    /** 硬闸门是否被触发（T23/P2）：这一档是被"命中高风险信号"压下来的。 */
    private boolean hardGateApplied;

    /** 闸门触发原因，未触发时为 null。 */
    private String hardGateReason;
}