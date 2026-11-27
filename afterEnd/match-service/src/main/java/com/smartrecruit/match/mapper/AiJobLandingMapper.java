package com.smartrecruit.match.mapper;

import com.smartrecruit.match.entity.LandedJob;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * T229：AI 找岗的岗位落库（只写 {@code job} 表的最小字段集，另有两条判重查询）。
 *
 * <p><b>为什么不放进 {@code ApplyQueueMapper}</b>：那个 mapper 的头注释写明"只读写本单
 * （T221）新建的两张表"，而这里是往 {@code job} 表<b>写</b> —— 性质不同，分开放，
 * 将来 job 表的落库口径要收敛进 job-service 时，只需要搬这一个文件。
 *
 * <p>六个服务共用同一个库，读 {@code job} 是既有做法（见 {@code ApplyQueueMapper}）；
 * 本单写它是 T229 工单点名的方案 A。判重沿用 T116：先按规范化链接，再按
 * {@code (source, source_job_id)}，最后才靠唯一键 {@code uk_source_jobid} 兜底。
 */
@Mapper
public interface AiJobLandingMapper {

    /**
     * 与 {@code ApplyQueueMapper#findLocalJobId} 同一个归一化口径：
     * 切掉 {@code ?} 与 {@code #} 之后逐字节比较。
     *
     * <p>字符串前面套 {@code BINARY}：{@code job.source_url} 的排序规则是
     * {@code utf8mb4_0900_ai_ci}（大小写不敏感），而 BOSS 的岗位 ID 是 base62、大小写敏感，
     * 不加 BINARY 会把两个只差大小写的不同岗位当成同一个。
     */
    String POSTING_MATCH = "BINARY SUBSTRING_INDEX(SUBSTRING_INDEX(source_url, '?', 1), '#', 1) = BINARY #{posting}";

    /**
     * 按平台岗位 ID 找（T116 判重键）。{@code uk_source_jobid} 保证至多一行。
     *
     * <p><b>ID 也要套 BINARY</b>：链接已经按字节比较了，ID 却沿用列的大小写不敏感排序规则，
     * 就会出现"两个只差大小写的 ID 被当成同一岗位"的不一致（T231 审查指出）。
     * 调用方必须先判 {@code sourceJobId != null} —— NULL 不参与唯一键，查了也查不到。
     */
    @Select("SELECT id FROM job WHERE source = #{source} "
            + "AND BINARY source_job_id = BINARY #{sourceJobId} LIMIT 1")
    Long findJobIdBySourceJob(@Param("source") String source, @Param("sourceJobId") String sourceJobId);

    /**
     * 按规范化链接找，<b>任何状态都算</b>：已下架（status=0）的岗位也复用那一行，
     * 既不重复落一条，也不擅自把它"复活"。
     */
    @Select("SELECT id FROM job WHERE " + POSTING_MATCH + " ORDER BY id LIMIT 1")
    Long findJobIdByPosting(@Param("posting") String posting);

    /**
     * 最小字段集落库：{@code status=1}（在招）、{@code miss_count=0}、{@code last_seen_at} 取发送时间。
     *
     * <p>{@code last_seen_at} 必须给值：job-service 的每日下架扫描把
     * {@code last_seen_at IS NULL} 也算作候选，留空等于第二天就可能被当成僵尸岗下架。
     * 薪资结构化三列、JD、行业等一律不填 —— 手上没有的数据不编，NULL 是它们的合法值。
     */
    @Insert("INSERT INTO job (source, source_url, source_job_id, title, company_name, city, salary_range, "
            + "status, miss_count, last_seen_at) "
            + "VALUES (#{source}, #{sourceUrl}, #{sourceJobId}, #{title}, #{companyName}, #{city}, "
            + "#{salaryRange}, 1, 0, #{lastSeenAt})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertLandedJob(LandedJob job);
}
