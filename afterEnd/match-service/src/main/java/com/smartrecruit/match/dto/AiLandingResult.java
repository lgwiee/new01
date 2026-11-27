package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * T229：一次"发送成功 → 落库"的结果（给 {@code apply_action_log} 留痕与接口回显用）。
 *
 * <p>比 {@link AiApplicationResult} 多了两样：落在哪个岗位、岗位是不是这次新建的 ——
 * 排查"为什么投递记录挂在了旧岗位上"时，这两个数比一句"成功"有用。
 */
@Data
public class AiLandingResult {

    /** 最终挂在 {@code job} 表的哪一行。 */
    private Long jobId;

    /** true = 这次把岗位新落进了 job 表；false = 复用了库里已有的那一行。 */
    private boolean jobCreated;

    private AiApplicationResult application;
}
