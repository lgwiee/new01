package com.smartrecruit.match.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.match.entity.Notification;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 站内通知的数据访问（T67 §C）。
 *
 * <p>列表 / 详情 / 删除等常规能力由 {@link BaseMapper} 提供；这里只额外写四条
 * {@link BaseMapper} 表达不了的语句，每一条都对应一个**明确的设计意图**：
 *
 * <ul>
 *   <li>{@link #insertIfAbsent} —— <b>幂等的核心</b>，见方法注释；</li>
 *   <li>{@link #selectUserIdsWithApplications} —— 定时扫描的入口；</li>
 *   <li>{@link #countUnread} —— 铃铛上的未读徽标；</li>
 *   <li>{@link #markRead} / {@link #markAllRead} —— 已读流转。</li>
 * </ul>
 */
@Mapper
public interface NotificationMapper extends BaseMapper<Notification> {

    /**
     * 插入一条通知；若 (user_id, type, biz_type, biz_id) 已存在则什么都不做。
     *
     * <p><b>为什么是 {@code ON DUPLICATE KEY UPDATE id = id} 而不是 {@code INSERT IGNORE}</b>：
     * 两者都能挡住唯一键冲突，但 {@code INSERT IGNORE} 会把**其它**错误（外键不存在、
     * 数据超长、类型不对）也一并降级成警告，于是真出了问题只会静默少一条通知；
     * {@code ON DUPLICATE KEY UPDATE id = id} 只处理重复键这一种情况，其余错误照常抛出。
     *
     * <p><b>为什么不覆盖内容</b>（不写 {@code content = VALUES(content)}）：
     * 幂等的语义是"同一件事只提醒一次"，不是"每条提醒都刷新"。重复执行时保持原样，
     * 用户才不会看到一条已读的提醒突然变成未读、或者文案悄悄换了天数。
     *
     * <p><b>返回值就是"这次真的新增了几条"</b>：插入成功 = 1，命中重复 = 0。
     * 调用方据此统计与打日志，不需要再查一次库。
     */
    @Insert("INSERT INTO notification (user_id, type, title, content, biz_type, biz_id) "
            + "VALUES (#{userId}, #{type}, #{title}, #{content}, #{bizType}, #{bizId}) "
            + "ON DUPLICATE KEY UPDATE id = id")
    int insertIfAbsent(Notification notification);

    /**
     * 所有"有投递记录"的用户 id（定时扫描的遍历入口）。
     *
     * <p>只取 user_id、不去 join 业务表判"有没有超期的"：超期判据里含"终态不算"和
     * "阈值 14 天"两个规则，把它们写进 SQL 就等于在 Java 之外又抄了一份规则；
     * 用户量级很小（每个人几条到几十条投递），逐用户判定反而更可控、更可读。
     */
    @Select("SELECT DISTINCT user_id FROM application")
    List<Long> selectUserIdsWithApplications();

    /** 某用户的未读数（铃铛徽标 / 列表页的未读数都取自这里，保证两处显示同一个数）。 */
    @Select("SELECT COUNT(*) FROM notification WHERE user_id = #{userId} AND is_read = 0")
    long countUnread(@Param("userId") Long userId);

    /**
     * 单条标记已读。
     *
     * <p>{@code user_id = #{userId}} 与 {@code is_read = 0} 两个条件都在 WHERE 里，
     * 而不是靠调用方先查再改：
     * <ul>
     *   <li>{@code user_id} —— 把"只能改自己的"这条约束落在 SQL 上，
     *       即使上层将来漏判归属，也不可能改到别人的通知；</li>
     *   <li>{@code is_read = 0} —— 重复点"已读"不会反复刷新 read_at（幂等）。</li>
     * </ul>
     *
     * @return 实际改动的行数：1 = 这次真的从未读变已读，0 = 本来就不存在 / 不是他的 / 已经读过
     */
    @Update("UPDATE notification SET is_read = 1, read_at = NOW() "
            + "WHERE id = #{id} AND user_id = #{userId} AND is_read = 0")
    int markRead(@Param("id") Long id, @Param("userId") Long userId);

    /**
     * 全部标记已读。
     *
     * <p>不需要"先查有几条未读" —— 返回的受影响行数就是"这次消化掉了几条"，
     * 直接回给前端比再查一次未读数更准（也少一次往返）。
     */
    @Update("UPDATE notification SET is_read = 1, read_at = NOW() "
            + "WHERE user_id = #{userId} AND is_read = 0")
    int markAllRead(@Param("userId") Long userId);
}
