package com.smartrecruit.match.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * T229：AI 找岗发送成功后落进 {@code job} 表的<b>最小字段集</b>
 * （既是 INSERT 的入参，也用 {@code id} 接自增主键）。
 *
 * <p>为什么不复用 job-service 的 {@code Job} 实体：那个类带着三十多个字段与一批
 * {@code exist=false} 的计算字段，而且不在本模块的依赖里。这里只带落库真正要写的九列，
 * 多一列都是给"最小字段集"开口子。
 *
 * <p>字段宽度是 {@code job} 表的硬约束（本机 {@code STRICT_TRANS_TABLES}，超长直接 1406）：
 * {@code title} 100 NOT NULL、{@code company_name} 50、{@code city} 20、{@code salary_range} 30。
 * 截断在 {@code AiApplicationLandingService#fit} 里按码点做。
 */
@Data
public class LandedJob {

    /** 自增主键，INSERT 后由 MyBatis 回填。 */
    private Long id;

    /** 来源平台，{@code boss}（与采集入库的大小写一致，T116 判重键的一半）。 */
    private String source;

    /** 规范化的 BOSS 职位链接。 */
    private String sourceUrl;

    /** 平台岗位 ID（T116）；抽不出为 null。 */
    private String sourceJobId;

    private String title;

    private String companyName;

    private String city;

    private String salaryRange;

    /** 最近一次被看到的时间；本单取发送时间（发送回执证明岗位页当时可达）。 */
    private LocalDateTime lastSeenAt;
}
