package com.smartrecruit.job.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;

/**
 * Python 采集端返回的单个职位（已由 CLI 清洗层 JobItem.from_api 处理过）。
 * 注意：BOSS 平台原始字段是 jobName/salaryDesc/cityName/encryptJobId，
 * 采集端已统一成下面的下划线命名，Java 侧无需再处理原始字段。
 */
@Data
public class BossJobItem {

    @JsonProperty("job_id")
    private String jobId;

    private String title;

    private String company;

    private String salary;

    private String city;

    private String district;

    private String experience;

    private String education;

    private List<String> skills;

    private List<String> welfare;

    private String industry;

    private String scale;

    private String stage;

    @JsonProperty("boss_name")
    private String bossName;

    @JsonProperty("boss_title")
    private String bossTitle;

    @JsonProperty("boss_active")
    private String bossActive;

    @JsonProperty("security_id")
    private String securityId;

    private Boolean greeted;

    private String source;

    @JsonProperty("source_url")
    private String sourceUrl;

    /** 平台原始 JSON，保留供后续分词、语义匹配或字段回溯 */
    @JsonProperty("raw_text")
    private String rawText;

    /**
     * 平台返回的**职位描述正文**（可选）。
     *
     * <p>T34/智联接入新增：智联的检索响应自带详情正文
     * （{@code jobDetailData.position.desc.description}，实测 20/20 有内容），
     * 所以不需要单独请求 detail 端点。BOSS 侧不提供该字段，故为可选。
     *
     * <p><b>T103 起它落到 {@code job.jd_text}</b>（不是 {@code job.description}）。
     * 那一列是 T19 可信度引擎解析用的**结构化标签串**（行业/规模/融资阶段/招聘者/技能），
     * 掺进正文会让等级判定偏移。本字段会先过一遍"像不像 JD"的判定
     * （{@code JobIngestServiceImpl#isJdLike}），不像就丢掉，绝不写回 description。
     */
    private String description;

    /**
     * 这一条的详情为什么没取到（T157）。
     *
     * <p>采集端对<b>每一条</b>补录失败的岗位写 {@code jd_error}（如 {@code HTTP_409}、
     * {@code NO_SECURITY_ID}），成功时该键缺失。缺失/成功都表现为 {@code null}，
     * 调用方拿它当"首个非空即根因"来用，不需要额外区分。
     */
    @JsonProperty("jd_error")
    private String jdError;
}
