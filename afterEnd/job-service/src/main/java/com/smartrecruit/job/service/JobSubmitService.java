package com.smartrecruit.job.service;

import com.smartrecruit.job.dto.JobSubmitRequest;
import com.smartrecruit.job.dto.JobSubmitResponse;
import com.smartrecruit.job.exception.SubmitRateLimitedException;

/**
 * 用户投稿岗位（T78 ④-1）。
 *
 * <p><b>与 {@code JobIngestService} 的分工</b>：那个是 admin-only 的"采集入库"
 * （批量、带采集参数、直接 {@code status=1} 上线）；本接口是"登录即可"的单条投稿
 * （{@code source=user_submit}、{@code status=0} 待审）。两者<b>都不复用对方的入口</b> ——
 * 把登录用户放进采集入口，等于让任何人往公开职位列表里灌数据。
 */
public interface JobSubmitService {

    /**
     * 受理一条投稿。
     *
     * @param request    投稿内容
     * @param submitterId 投稿人（**由 Controller 从 token 解析后传入**，
     *                    绝不接受请求体里的 userId —— 否则"谁投的"就由调用方说了算）
     * @return 受理结果（含新岗位 id）
     * @throws IllegalArgumentException    任一字段不合法（必填缺失 / 超长 / 链接形态不对）→ Controller 外的全局处理器回 400
     * @throws SubmitRateLimitedException  触发频控 → Controller 翻成 body.code=429
     */
    JobSubmitResponse submit(JobSubmitRequest request, Long submitterId);
}
