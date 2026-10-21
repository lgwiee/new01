package com.smartrecruit.job.dto;

import lombok.Data;

import java.util.List;

/**
 * T96 任务1：批量可信度请求体。
 *
 * <p><b>为什么是 POST + body 而不是 GET + 查询串</b>：一次要传最多 50 个 id，
 * 拼在 URL 上会撞上服务端与中间件的 URI 长度限制，而"20 条推荐 = 20 个 id"
 * 是常态不是特例。POST 也不改变语义 —— 它只是把一批只读查询打包，
 * 除了"未落库的岗位会被算一遍并回写"（与单条接口完全相同的副作用），
 * 不产生任何新状态。
 */
@Data
public class CredibilityBatchRequest {

    /** 要查的岗位 id。重复会被去重；不存在的 id 在响应里对应 null。 */
    private List<Long> jobIds;
}
