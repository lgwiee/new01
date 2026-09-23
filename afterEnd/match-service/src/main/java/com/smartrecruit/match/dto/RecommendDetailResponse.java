package com.smartrecruit.match.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 单条推荐详情：匹配结果 + 岗位详情 + 简历摘要。
 *
 * <p>为什么不直接返回 {@code JobDetailDTO} 再单独塞分数：前端
 * {@code MatchDetail.vue} 是**平铺**读取的——它直接取 data.matchScore、
 * data.title、data.city、data.skills、data.welfare……并不区分"匹配部分"
 * 和"岗位部分"。所以这里做成扁平结构，一个对象喂一整个页面。
 */
@Data
public class RecommendDetailResponse {

    // ---------- 匹配结果 ----------
    private BigDecimal matchScore;

    /** 匹配档位 A–E（铁律 A：对外必须同时给五档）。 */
    private String band;

    /** 档位中文文案，如"强烈推荐"/"推荐"。 */
    private String bandLabel;

    /** 评分明细，JSON 字符串。 */
    private String scoreDetail;

    // ---------- 岗位详情 ----------
    private Long jobId;

    private String source;

    private String title;

    private String companyName;

    private String city;

    private String salaryRange;

    private String experienceRequired;

    private String educationRequired;

    private String welfare;

    private String description;

    private List<String> skills;

    // ---------- 简历摘要 ----------
    private Long resumeId;

    private String resumeName;

    private String expectedCity;

    private String expectedSalary;

    /**
     * 薪资差距的结构化结论（T60 / E5）。
     *
     * <p><b>为什么这里也挂一份</b>：本对象是 {@code MatchDetail.vue} <b>进页面就加载</b>的数据，
     * 不调 AI、不花额度。薪资差距是<b>规则算出来的</b>，本来就该一进页面就能看见；
     * 若只挂在 {@code /api/match/explain} 上，用户必须点一次「生成 AI 解读」才看得到，
     * 等于把规则结论绑在 AI 按钮上 —— 既不好用，也会让"没额度就看不到"变成常态。
     *
     * <p>{@code /api/match/explain} 的响应里也有一份，两者由同一个
     * {@code SalaryGapAnalyzer} 产出，口径不可能分叉。
     */
    private SalaryGapView salaryGap;
}
