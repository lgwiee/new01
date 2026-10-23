package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.job.entity.UserReportStat;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 标注行为统计表的读写（T107）。
 *
 * <p>并发控制只有一处：{@link #selectForUpdate}。用户连点两下时，
 * 两个请求都会走到"读今天的已用条数 → 判断是否超限 → 写入"，
 * 不加锁就会两边都读到 9、都判断"没超"，然后把当日用量写成 11。
 * 行锁把这一步串行化 —— 而且锁的粒度是<b>当前用户自己那一行</b>，不会互相排队。
 */
@Mapper
public interface UserReportStatMapper extends BaseMapper<UserReportStat> {

    /**
     * 确保该用户有一行统计记录（没有则插一条全零的）。
     *
     * <p>用 {@code ON DUPLICATE KEY} 而不是"先查再插"：并发首标时两个请求都可能查到"没有"。
     * 影响行数 1 = 新建，0 = 已存在 —— 两者都可继续，调用方不需要区分。
     */
    @Insert("INSERT INTO user_report_stat (user_id, day, report_count, malicious_days) "
            + "VALUES (#{userId}, CURDATE(), 0, 0) "
            + "ON DUPLICATE KEY UPDATE user_id = user_id")
    int insertIfAbsent(@Param("userId") Long userId);

    /**
     * 取该用户那一行并<b>加行锁</b>（必须在事务里调用）。
     *
     * <p>刻意用 {@code SELECT *} 而不是只取需要的列：这一行只有 6 列、宽度极小，
     * 而 {@code BaseMapper} 的字段映射已经由 {@code map-underscore-to-camel-case} 处理，
     * 手写列名反而容易和实体漂移。
     */
    @Select("SELECT * FROM user_report_stat WHERE user_id = #{userId} FOR UPDATE")
    UserReportStat selectForUpdate(@Param("userId") Long userId);

    /**
     * 清除封禁（管理端"解除限制"按钮）。
     *
     * <p>必须用显式 SET 而不是 {@code updateById}：目标是把 {@code banned_until} 置回
     * {@code NULL}，而 MyBatis-Plus 的 {@code updateById} 默认<b>忽略 null 字段</b> ——
     * 用它会"看起来执行成功、其实什么都没改"。
     *
     * <p>同时把 {@code malicious_days} 归零：否则解除封禁后下一次驳回，
     * 连续天数会从 4 直接续上、立刻又变成永久封禁，等于"解除了但一秒后又封"。
     */
    @Update("UPDATE user_report_stat SET banned_until = NULL, malicious_days = 0 WHERE user_id = #{userId}")
    int clearBan(@Param("userId") Long userId);
}
