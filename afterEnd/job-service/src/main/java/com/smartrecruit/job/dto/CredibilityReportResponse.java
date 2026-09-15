package com.smartrecruit.job.dto;

import com.smartrecruit.job.credibility.CredibilitySignal;
import lombok.Data;

import java.util.List;

/**
 * 单条岗位的可信度报告。
 *
 * <p>除了等级与信号清单，还带出岗位的身份信息（公司名 / 招聘方身份）——
 * 单独看一个 L4 没有意义，必须能看到"是谁、为什么"。
 */
@Data
public class CredibilityReportResponse {

    private Long jobId;
    private String title;
    private String companyName;

    /** DIRECT / HEADHUNTER / STAFFING / OUTSOURCING / UNKNOWN */
    private String employerType;
    private String employerTypeLabel;

    /** L1–L5 */
    private String credibilityLevel;
    private String credibilityLabel;
    private int credibilityScore;

    /** 命中的全部信号，每条都带 matchedText */
    private List<CredibilitySignal> signals;

    /**
     * 一句话免责说明。
     *
     * <p>必须随报告一起返回：这个分数一旦离开上下文就极易被读成"真假判决"，
     * 而它不是。写在这里比写在文档里有效 —— 文档没人看，接口返回天天见。
     */
    private String disclaimer;
}
