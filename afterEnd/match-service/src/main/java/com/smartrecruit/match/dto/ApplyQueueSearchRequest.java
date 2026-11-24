package com.smartrecruit.match.dto;

import lombok.Data;

/** POST /api/apply/queue/search 的请求体。 */
@Data
public class ApplyQueueSearchRequest {

    /** 搜索关键词，必填。 */
    private String keyword;

    /** 城市，可选。 */
    private String city;

    /** 要几条，缺省 10，上限 50（防呆：一次检索不该把风控额度打光）。 */
    private Integer limit;
}
