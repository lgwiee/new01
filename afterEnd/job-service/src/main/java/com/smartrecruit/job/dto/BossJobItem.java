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
}
