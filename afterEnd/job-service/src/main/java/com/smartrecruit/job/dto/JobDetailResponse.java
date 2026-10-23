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

    /**
     * 结构化标签串（`行业：…；规模：…；招聘者：…`）。
     *
     * <p><b>T103 起它不再是"给人看的职位描述"</b>：详情页必须读 {@link #jdText}。
     * 仍然保留在这里，是为了兼容老前端与排障（"这条岗位的标签串是什么"）。
     */
    private String description;

    /**
     * JD 正文（岗位职责 / 任职要求原文）。T103 新增。
     *
     * <p>为什么只在<b>详情</b>返回、列表不带：这是一段最长数千字的正文，
     * 列表一页 20 条会把包体从几十 KB 顶到几百 KB，
     * 而列表卡片根本不显示它（T91 瘦身的口径）。
     */
    private String jdText;

    /** JD 来源：{@code detail} / {@code detail_list} / {@code manual} / {@code raw_fallback}；无正文为 null。 */
    private String jdSource;

    private LocalDateTime publishedAt;
    private List<String> skills;

    // ==================== T102：下架状态 ====================

    /**
     * 1 = 在招，0 = 已下架（或用户投稿待审）。
     *
     * <p>为什么详情接口要把它返回：前端只有在拿到"已下架 + 原因"时才可能显示
     * 「该岗位已下架（详情页连续 3 次打不开 · 2026-10-22 11:30）」，
     * 而不是现在那句含糊的"可能已被下架或链接有误"。
     *
     * <p>注意：<b>未审核的用户投稿不会走到这里</b> —— 服务端对非管理员仍然返回
     * "岗位不存在"（不泄露"存在但未审"）。只有 {@link #offlineReason} 非空的
     * （= 真正下架过的）才会带着 status=0 返回给普通用户。
     */
    private Integer status;

    /** 下架原因：{@code detail_404} / {@code not_in_list_7d} / {@code manual}；在招为 null。 */
    private String offlineReason;

    /** 下架时间；在招为 null。 */
    private LocalDateTime offlineAt;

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
     * 这一行最后被写入的时间。前端文案："最近更新 X"。
     *
     * <p><b>T43：它不再承担"数据有多旧"的口径</b> —— 回填、上下线切换这类非数据写入都会刷新它
     * （S6 实证）。页面照实显示"最近更新"，但新鲜度一律看 {@link #freshnessDays}（采集时间）。
     */
    private LocalDateTime updatedAt;

    /**
     * 距<b>采集时间</b>（{@code created_at}）的整天数。
     * 采集时间为空时为 null（不填 0，也不拿 updatedAt 顶替 —— 见 FreshnessUtils）。
     */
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