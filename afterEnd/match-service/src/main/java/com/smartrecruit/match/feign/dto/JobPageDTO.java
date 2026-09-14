package com.smartrecruit.match.feign.dto;

import lombok.Data;

import java.util.List;

/**
 * 承接 job-service {@code GET /api/job/list} 返回的 MyBatis-Plus {@code IPage<Job>} 的 JSON。
 *
 * <p>为什么不直接在 Feign 方法上写 {@code Result<IPage<Job>>}：
 * IPage 是接口，Jackson 反序列化时需要具体实现类才能实例化，声明成接口会在
 * 解码阶段直接抛异常。这里用一个只含所需字段的具体类接，多余字段（pages /
 * orders / optimizeCountSql …）由 Jackson 忽略（Spring Boot 默认
 * FAIL_ON_UNKNOWN_PROPERTIES=false）。
 */
@Data
public class JobPageDTO {

    /** 当前页的岗位列表。 */
    private List<JobDetailDTO> records;

    /** 命中总数，用于确认是否发生了分页截断。 */
    private Long total;
}
