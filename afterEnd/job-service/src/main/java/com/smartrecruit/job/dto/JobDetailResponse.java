package com.smartrecruit.job.dto;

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
}