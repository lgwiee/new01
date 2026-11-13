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

    // ==================== T117：展示层聚合字段 ====================

    /**
     * 该卡片代表的「同城同名」组里原来有几条（含本条）。
     * 1 = 没有重复（绝大多数）；&gt;1 时前端渲染「同城还有 N 条相同岗位」。
     */
    private Integer groupCount;

    /**
     * 同 {@code source+title+company} 但<b>不同 city</b> 的行数。
     *
     * <p>为什么只提示、不合并：这些是平台给的<b>不同 jobId</b>，属于真实独立岗位
     * （同一公司在多城市分别招人）。合并会删掉真实岗位，且让投递记录指错城市。
     */
    private Integer otherCities;

    /**
     * 同 {@code source+title+company} 但<b>不同 city</b> 的城市数。
     *
     * <p>与 {@link #otherCities} 的区别：2 个城市可能有 5 条岗位，
     * 前端文案「另有 N 个城市也在招」必须用这个数，用行数会说成"5 个城市"。
     */
    private Integer otherCityCount;

    /**
     * 被合并掉的同城其它行（不含本条），供前端「点击展开」直接渲染 ——
     * 不必再为它们逐个发详情请求。
     *
     * <p>{@code groupCount == 1} 时为空列表（不返回 null，前端少一处判空）。
     */
    private java.util.List<JobDuplicateVO> duplicates;

    // ==================== T201：每条结果的命中字段判定（不删结果） ====================

    /**
     * 命中的字段档位：{@code title} / {@code title_company} / {@code description}。
     *
     * <p>标题命中优先（见 {@code RelevanceMatcher}）。没搜关键词时为 {@code null}
     * —— 此时不做相关性判定，列表行为与改造前逐字一致。
     * 注意这是<b>结果</b>上的判定，与请求参数 {@code keywordScope}（查询范围）同名但不同义。
     */
    private String matchScope;

    /** 相关性：{@code high}（标题命中）/ {@code medium}（公司名）/ {@code low}（仅内容）。 */
    private String relevance;

    /**
     * 标题规则标记，命中时为固定值 {@code title_blacklist}。
     *
     * <p><b>只有请求带 {@code includeFiltered=true} 才填</b>（普通用户默认看不到），
     * 但无论填不填，这条岗位都<b>照常返回</b> —— 本单没有按规则删结果的分支。
     */
    private String filteredReason;
}

