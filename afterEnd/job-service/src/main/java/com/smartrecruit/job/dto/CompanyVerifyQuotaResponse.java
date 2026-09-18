package com.smartrecruit.job.dto;

import lombok.Data;

import java.util.List;

/**
 * "额度说明"接口的响应体（{@code GET /api/job/verify-quota-note}）。
 *
 * <p><b>为什么要专门开一个接口返回一段文案：</b>
 * 这个功能按用户点击消耗账号额度。用户有权在点之前知道这件事，
 * 而不是点完之后发现额度少了。把说明做成接口返回而不是前端硬编码，
 * 是为了保证"额度口径"只有一处定义 —— 改了这里，前端跟着变，
 * 不会出现界面写 10 家里逻辑只让查 5 家这种对不上的情况。
 */
@Data
public class CompanyVerifyQuotaResponse {

    /** 主说明文案。 */
    private String note;

    /** 单次请求上限（家）。 */
    private int maxBatchPerRequest;

    /** 单家公司的最大调用次数（锚定 + 登记）。 */
    private int maxCallsPerCompany;

    /** 已缓存的公司重复查看需要几次调用。恒为 0。 */
    private int cachedCalls;

    /** 零成本那一路：官方公示系统检索地址前缀（后端不拼公司名，前端 encode 后拼接）。 */
    private String officialSiteUrl;

    /** 去官方公示系统要看哪几项。给链接不够，得告诉用户看什么。 */
    private List<String> officialChecklist;

    /** 明确写清楚"本功能不做什么"。 */
    private String disclaimer;
}
