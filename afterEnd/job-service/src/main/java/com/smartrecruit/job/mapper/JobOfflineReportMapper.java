package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.job.dto.OfflineReportRow;
import com.smartrecruit.job.entity.JobOfflineReport;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 岗位下架标注的读写（T107）。
 *
 * <p>复杂查询（列表 join、动态筛选）放在 {@code mapper/JobOfflineReportMapper.xml}；
 * 这里用注解的几条都是"一句话能说清、且不随参数变化"的统计语句。
 */
@Mapper
public interface JobOfflineReportMapper extends BaseMapper<JobOfflineReport> {

    /**
     * 某用户当日的标注条数。
     *
     * <p>这是限额的<b>真实口径</b>（明细表），{@code user_report_stat.report_count} 是它的缓存。
     * 两者不一致时以本方法为准 —— 验收时用 SQL 造数（直接往明细表插记录）也能让限额逻辑
     * 立刻生效，不必同时维护统计表。
     */
    @Select("SELECT COUNT(*) FROM job_offline_report WHERE user_id = #{userId} AND created_at >= CURDATE()")
    int countTodayByUser(@Param("userId") Long userId);

    /**
     * 某用户所有"被判定为恶意"的驳回日期（去重、倒序）。
     *
     * <p>连续天数由 Java 侧算（{@code countMaliciousStreak}），不写成 SQL：
     * 递归 CTE 在 MySQL 8 能写，但这条链路的输入最多几十行，
     * 在 Java 里数一遍更直观、也更容易在答辩时讲清楚"断一天清零"是怎么判的。
     */
    @Select("SELECT DISTINCT DATE(reviewed_at) FROM job_offline_report "
            + "WHERE user_id = #{userId} AND status = 2 AND reviewed_at IS NOT NULL "
            + "  AND review_note LIKE CONCAT('%', #{marker}, '%') "
            + "ORDER BY DATE(reviewed_at) DESC")
    List<LocalDate> selectMaliciousDays(@Param("userId") Long userId, @Param("marker") String marker);

    /** 某用户今天被判定为恶意的条数（管理端"今日恶意"用；口径与上面一致）。 */
    @Select("SELECT COUNT(*) FROM job_offline_report "
            + "WHERE user_id = #{userId} AND status = 2 AND reviewed_at >= CURDATE() "
            + "  AND review_note LIKE CONCAT('%', #{marker}, '%')")
    int countMaliciousTodayByUser(@Param("userId") Long userId, @Param("marker") String marker);

    /** 同岗位除本条外还有多少条待核实（确认下架时要一并置为重复忽略）。 */
    @Select("SELECT COUNT(*) FROM job_offline_report "
            + "WHERE job_id = #{jobId} AND status = 0 AND id <> #{excludeId}")
    int countOtherPending(@Param("jobId") Long jobId, @Param("excludeId") Long excludeId);

    /**
     * 把同岗位其它待核实记录置为"重复忽略"。
     *
     * <p>只在<b>确认下架</b>时调用：一条岗位被确认下架后，剩下的待核实已经没有处理意义
     * （岗位已经不在列表里了）。驳回时<b>不</b>动其它记录 —— 别人可能给出了不同的、
     * 更具体的理由，管理员仍应逐条看到。
     */
    @Update("UPDATE job_offline_report "
            + "SET status = 3, reviewed_by = #{reviewedBy}, reviewed_at = #{reviewedAt}, review_note = #{note} "
            + "WHERE job_id = #{jobId} AND status = 0 AND id <> #{excludeId}")
    int ignoreOtherPending(@Param("jobId") Long jobId,
                           @Param("excludeId") Long excludeId,
                           @Param("reviewedBy") Long reviewedBy,
                           @Param("reviewedAt") LocalDateTime reviewedAt,
                           @Param("note") String note);

    /**
     * 管理端队列分页查询（动态条件见 XML）。
     *
     * <p>排序口径（工单指定）：<b>该岗位被标注次数 desc，最早标注时间 asc</b>。
     * 同次数时"挂得最久的先处理"，这样队列不会因为新记录不断插入而把旧记录压到后面。
     */
    IPage<OfflineReportRow> selectReviewPage(Page<OfflineReportRow> page,
                                             @Param("status") Integer status,
                                             @Param("source") String source,
                                             @Param("from") LocalDate from,
                                             @Param("to") LocalDate to,
                                             @Param("keyword") String keyword);

    /** 管理端队列的单行回显（管理端操作后返回新状态，见 XML 的 reviewSelect 片段）。 */
    OfflineReportRow selectReviewRow(@Param("id") Long id);

    /** 队列顶部统计（一次查询拿全，避免 3 条独立 SQL 之间出现时间差）。 */
    Map<String, Object> selectStats(@Param("marker") String marker);

    /** 某用户当前是否在封禁期内（队列行上显示"该用户已被限制标注"）。 */
    @Select("SELECT COUNT(*) FROM user_report_stat WHERE user_id = #{userId} AND banned_until IS NOT NULL AND banned_until > NOW()")
    int countBannedUsers(@Param("userId") Long userId);
}
