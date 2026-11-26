package com.smartrecruit.match.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.match.dto.ApplicationView;
import com.smartrecruit.match.entity.Application;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 投递流水线的数据访问（T16/P3）。
 *
 * <p>列表/看板要显示岗位标题与公司，所以在库里直接 join {@code job} 拿一次 ——
 * 而不是给每条投递发一次 job-service 的 Feign 调用（那会变成 N+1 次跨服务往返）。
 * 六个服务共用一个库，读取 {@code job} 是既有做法（见 {@code ScoringDataMapper} 的头注释）。
 *
 * <p><b>列别名必须和 Java 字段名对得上</b>：{@code map-underscore-to-camel-case}
 * 只做"下划线 → 驼峰"，不会把 {@code job_title} 变成别的名字，
 * 也不会把 {@code company_name} 变成 {@code company}。
 */
@Mapper
public interface ApplicationMapper extends BaseMapper<Application> {

    String VIEW_SELECT = "SELECT a.*, j.title AS job_title, j.company_name AS company_name, "
            + "j.city AS city, j.salary_range AS salary_range, j.source_url AS job_source_url, m.resume_id, "
            + "q.id AS ai_queue_id, q.status AS ai_queue_status "
            + "FROM application a LEFT JOIN job j ON j.id = a.job_id "
            + "LEFT JOIN match_record m ON m.id = a.match_id AND m.user_id = a.user_id AND m.job_id = a.job_id "
            + "LEFT JOIN apply_queue q ON q.id = (SELECT chosen.id FROM apply_queue chosen "
            + "WHERE chosen.user_id = a.user_id AND chosen.job_id = a.job_id "
            + "AND BINARY SUBSTRING_INDEX(SUBSTRING_INDEX(chosen.job_url, '?', 1), '#', 1) "
            + "= BINARY SUBSTRING_INDEX(SUBSTRING_INDEX(j.source_url, '?', 1), '#', 1) "
            + "ORDER BY (chosen.status = 'SENT') DESC, chosen.id DESC LIMIT 1) ";

    /** 某用户全部投递 + 岗位摘要，按"最近有动作"倒序。 */
    @Select(VIEW_SELECT + "WHERE a.user_id = #{userId} "
            + "ORDER BY a.updated_at DESC, a.id DESC")
    List<ApplicationView> selectViewsByUserId(@Param("userId") Long userId);

    /** 单条投递 + 岗位摘要（状态变更后回显用）。 */
    @Select(VIEW_SELECT + "WHERE a.id = #{id}")
    ApplicationView selectViewById(@Param("id") Long id);

    /**
     * 某用户对某岗位的全部投递行。
     *
     * <p>返回 List 而不是 1 条：写入时的去重要看"有没有"，健康检查要看"有几条"，
     * 同一个查询两种用法。按 id 升序，保证健康检查报出的重复行顺序稳定（可复现）。
     */
    @Select("SELECT * FROM application WHERE user_id = #{userId} AND job_id = #{jobId} ORDER BY id")
    List<Application> selectByUserAndJob(@Param("userId") Long userId, @Param("jobId") Long jobId);

    @Select("SELECT EXISTS(SELECT 1 FROM match_record WHERE id = #{matchId} AND user_id = #{userId} AND job_id = #{jobId})")
    boolean ownsMatch(@Param("userId") Long userId, @Param("jobId") Long jobId, @Param("matchId") Long matchId);

    @Update("UPDATE application SET match_id = #{matchId}, updated_at = updated_at "
            + "WHERE id = #{id} AND user_id = #{userId} AND match_id IS NULL")
    void linkMatch(@Param("id") Long id, @Param("userId") Long userId, @Param("matchId") Long matchId);

    /** 某用户全部投递原始行（健康检查在内存里判非法值/超期，避免把状态码写进 SQL）。 */
    @Select("SELECT * FROM application WHERE user_id = #{userId} ORDER BY id")
    List<Application> selectAllByUserId(@Param("userId") Long userId);

    /**
     * 岗位是否存在。
     *
     * <p>建表时 {@code job_id} 上是有外键的，所以这一步不是"防脏数据"的必需品 ——
     * 加它只是为了让错误发生在<b>能给出一句人话</b>的地方：
     * 外键冲突会抛 SQLIntegrityConstraintViolationException（500 + 一坨数据库原文），
     * 而这里能返回"岗位不存在：jobId=999"。同一件事，用户看到的差别很大。
     */
    @Select("SELECT COUNT(*) FROM job WHERE id = #{jobId}")
    int countJob(@Param("jobId") Long jobId);

    /** 岗位标题（健康检查报告里要写清"卡住的是哪一个岗位"）。查不到返回 null。 */
    @Select("SELECT title FROM job WHERE id = #{jobId}")
    String selectJobTitle(@Param("jobId") Long jobId);
}
