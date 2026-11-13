package com.smartrecruit.match.service;

import com.smartrecruit.match.dto.NotificationPageView;

import java.util.List;
import java.util.Map;

/**
 * 站内通知（T67 §C）。
 *
 * <p><b>触发时机：两个入口 + 一个幂等生成器</b>（工单 §C.2 允许提第三条方案，这里是第三条）：
 *
 * <ol>
 *   <li>{@code @Scheduled} 定时扫描（{@code NotificationScanTask}）—— 这才是"系统主动提醒"的那一半：
 *       哪怕用户从不打开通知页，到点也会替他把提醒生成出来，符合"站内通知"的本意。</li>
 *   <li><b>读接口惰性兜底</b>（{@link #list}、{@link #unreadCount} 进入时先跑一次本用户）——
 *       定时任务可能还没到点（服务刚启动）、或者服务在到点那一刻刚好没在跑。
 *       两个读入口都补一次，就能保证"用户看到的未读数一定是当下的实情"，而不会出现
 *       "明明有一条卡了一个月的投递，徽标却是 0"。</li>
 *   <li>两者调用的是<b>同一个</b> {@link #generateForUser}，幂等由数据库唯一键保证 ——
 *       所以"两个入口"不会带来重复提醒，这是这个方案敢这么设计的前提。</li>
 * </ol>
 *
 * <p>为什么不用"①纯定时"或"②纯惰性"单独一条：
 * 只用①，服务重启后到点前徽标会短暂失真（验收时也难等）；
 * 只用②，通知就退化成"打开页面才算"的页面内提醒 —— 正是用户明确否掉的那种形态。
 */
public interface NotificationService {

    /**
     * 我的通知列表（分页，新的在前），响应里带未读数。
     *
     * <p>进入时先对该用户跑一次幂等生成（见类注释第 2 点），所以这个接口同时承担"提醒出口"。
     *
     * @param userId   只由调用方从 token 解析后传入，绝不接受前端参数
     * @param category T193 分类 Tab：all / application / report / announcement；
     *                 服务端按 biz_type 过滤，分页的 total 才是"这一类"的总数
     */
    NotificationPageView list(Long userId, int page, int size, String category);

    /** 未读数（铃铛徽标）。同样先跑一次幂等生成，保证徽标反映实情。 */
    long unreadCount(Long userId);

    /** T193：某类型的未读数（管理端「待核实」角标用）。 */
    long unreadCountByType(Long userId, String type);

    /** T193：把某类型一次标为已读（管理员打开核实队列时清角标），返回消化的条数。 */
    int markReadByType(Long userId, String type);

    /** T193：首页横幅 —— 当前用户未读且仍然有效的公告（已撤回/过期的不返回）。 */
    List<Map<String, Object>> unreadAnnouncements(Long userId);

    /**
     * 为某个用户生成"投递超期未更新"提醒。**幂等**：已存在的不会重复插入。
     *
     * @return 本次真正新增的条数（0 表示该生成的都已经生成过了）
     */
    int generateForUser(Long userId);

    /**
     * 为所有"有投递记录"的用户各跑一次 {@link #generateForUser}（定时任务用）。
     *
     * @return 本次全库真正新增的条数
     */
    int generateForAllUsers();

    /**
     * 标记单条已读。
     *
     * @return true = 这条通知存在且属于该用户（已读/未读都算成功）；
     *         false = 不存在**或**不属于该用户 —— 两种情况返回同一个结果，
     *         调用方据此回同一个错误，从而无法用 id 探测别人的通知是否存在
     */
    boolean markRead(Long userId, Long notificationId);

    /** 全部标记已读，返回本次实际消化的条数。 */
    int markAllRead(Long userId);
}
