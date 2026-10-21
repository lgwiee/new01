package com.smartrecruit.match.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 推荐列表里的单条岗位。
 *
 * <p>字段名刻意与 {@code frontEnd/src/views/seeker/MatchRecommend.vue} 里
 * 构造卡片对象时读取的字段一一对应（jobId / title / companyName / city /
 * salaryRange / welfare / matchScore / scoreDetail），前端不需要再做字段映射。
 *
 * <p>这里不返回 skills：{@code /api/job/list} 只给 job 主表字段，技能在
 * job_skill 关联表里，要拿得一条一次 Feign 调用（43 条岗位 = 43 次往返）。
 * P0 不为此扩大调用量；技能标签在单条详情接口里返回。
 */
@Data
public class RecommendItem {

    private Long jobId;

    private String title;

    private String companyName;

    private String city;

    private String salaryRange;

    private String experienceRequired;

    private String educationRequired;

    private String welfare;

    private BigDecimal matchScore;

    /** 匹配档位 A–E（铁律 A：对外必须同时给五档）。 */
    private String band;

    /** 档位中文文案，如"强烈推荐"/"推荐"。 */
    private String bandLabel;

    /** 评分明细，JSON 字符串，与 match_record.score_detail 同结构。 */
    private String scoreDetail;

    /**
     * 岗位来源平台（boss / zhilian / liepin）。
     *
     * <p>2026-10-21 新增：匹配列表要能区分平台 —— 同一份"Java工程师"可能来自三个源，
     * 不标注的话用户分不清是哪个平台抓的，也没法判断"这个公司是不是猎头代招"。
     */
    private String source;
}
