package com.smartrecruit.job.dto;

import com.smartrecruit.job.company.CompanyVerification;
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
     * T29：工商主体核验段。<b>只读缓存，不触发任何外部调用。</b>
     *
     * <p>状态为 {@code UNCHECKED} 表示"还没核验过"——这是一个正常的、零成本的状态，
     * 不是错误。前端据此显示"未核验"并提供两个按钮（官方公示系统 / 天眼AI）。
     *
     * <p>向后兼容：这个字段是<b>新增</b>的，老前端不认它也不受影响；
     * 而 {@code credibilityLevel} 等既有字段在未核验时取值与 T23 完全一致。
     */
    private CompanyVerification companyVerification;

    /**
     * 一句话免责说明。
     *
     * <p>必须随报告一起返回：这个分数一旦离开上下文就极易被读成"真假判决"，
     * 而它不是。写在这里比写在文档里有效 —— 文档没人看，接口返回天天见。
     */
    private String disclaimer;
}
