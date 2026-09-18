package com.smartrecruit.job.dto;

import com.smartrecruit.job.company.CompanyVerification;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 批量核验的响应体（{@code POST /api/job/verify-companies}）。
 *
 * <p>除了逐家结论，还必须把<b>这次花了多少额度</b>讲清楚：{@code cliCalls} 是
 * 本次真实发生的 CLI 调用次数，{@code cacheHits} 是靠缓存省下的家数。
 * 用户点了一个按钮、额度少了多少次，应该能当场对上账。
 */
@Data
public class CompanyVerifyBatchResponse {

    /** 入参里的公司名个数（含重复项）。 */
    private int requested;

    /** 去重后真正处理的个数。 */
    private int processed;

    /** 命中缓存、本次 0 次 CLI 调用的个数。 */
    private int cacheHits;

    /** 因匿名/占位名被本地规则挡下、0 次 CLI 调用的个数。 */
    private int anonymousSkipped;

    /** 本次批量产生的 CLI 调用次数。 */
    private long cliCalls;

    /** 逐家结论。顺序与去重后的入参一致。 */
    private List<CompanyVerification> results = new ArrayList<>();

    /** 额度说明文案。 */
    private String quotaNote;

    /** 汇总说明。 */
    private String note;
}
