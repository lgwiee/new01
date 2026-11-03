package com.smartrecruit.job.budget;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 预占单 Mapper（T147）。
 *
 * <p>结算同样用 {@code SELECT ... FOR UPDATE}：同一个 reservationId 被并发结算
 * （比如前端重复点了两次"结束"，或两个线程都走到 finally）时，
 * 只有第一个能读到 {@code status=0} 并退款；第二个读到的是终态，
 * 直接返回"已结算"而<b>不会再退一次</b>。没有这把锁，重复退款是必然发生的
 * —— 只要两次结算的 {@code SELECT} 都发生在第一次 {@code UPDATE} 之前。
 */
@Mapper
public interface CrawlPageReservationMapper extends BaseMapper<CrawlPageReservation> {

    /** 锁定并读取预占单（必须在事务内）。 */
    @Select("SELECT * FROM crawl_page_reservation WHERE reservation_id = #{reservationId} FOR UPDATE")
    CrawlPageReservation selectForUpdate(@Param("reservationId") String reservationId);

    /**
     * 把超时未上报的预占单标记为 {@code status=2}。
     *
     * <p>只改状态、<b>不退款</b> —— 额度在预占时就已扣掉，"没上报不退"是刻意的反绕过设计。
     * 这一步的价值是让"账上还有多少张悬着的单"可查，而不是把钱退回去。
     *
     * @return 受影响行数
     */
    @Update("UPDATE crawl_page_reservation "
            + "SET status = 2, finished_at = #{now} "
            + "WHERE status = 0 AND created_at < #{before}")
    int markUnreported(@Param("before") LocalDateTime before, @Param("now") LocalDateTime now);

    /**
     * 当天该用户<b>某平台</b>的预占单数量（按状态过滤；status 为 null 时不过滤）。
     *
     * <p>T168 起必须带 platform：三个平台各自"预占中几张单"，是额度条上
     * "这 150 里有 120 是正在跑的"那句解释的来源。跨平台加总只会给出
     * 一个"看起来很多但不知道是谁花的"数字。
     */
    @Select("<script>SELECT COUNT(*) FROM crawl_page_reservation "
            + "WHERE user_id = #{userId} AND budget_date = #{budgetDate} AND platform = #{platform} "
            + "<if test='status != null'>AND status = #{status}</if>"
            + "</script>")
    int countByUserAndDate(@Param("userId") Long userId,
                           @Param("budgetDate") LocalDate budgetDate,
                           @Param("platform") String platform,
                           @Param("status") Integer status);

    /** 对账用：读取某一天的全部预占单（只读，不加锁）。 */
    @Select("SELECT * FROM crawl_page_reservation WHERE budget_date = #{date}")
    java.util.List<CrawlPageReservation> selectByBudgetDate(@Param("date") LocalDate date);
}
