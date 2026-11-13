package com.smartrecruit.match.dto;

import com.smartrecruit.match.entity.Notification;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 通知列表的分页结果（T67 §C）。
 *
 * <p><b>未读数为什么跟列表放在同一个响应里</b>：铃铛上的徽标和列表页的"未读 N 条"
 * 必须永远显示同一个数。如果分成两个接口，两个请求之间刚好插进来一条新通知，
 * 用户就会看到"徽标 3、页面说 2"这种自相矛盾的画面。放在一次事务性读取的同一个响应里，
 * 两者天然一致。
 */
@Data
public class NotificationPageView {

    /** 当前页的通知（倒序：新的在前）。 */
    private List<Notification> records;

    /** 满足条件的总条数。 */
    private long total;

    private long page;

    private long size;

    private long pages;

    /** **全部**未读数（不是当前页里的未读数）。铃铛徽标用这个值。 */
    private long unreadCount;

    /**
     * T193：按分类的未读数（application / report / announcement），通知页 Tab 红点用。
     * 与 {@link #unreadCount} 来自同一套过滤条件，加总可能对不上"其它"类通知
     * （如发给管理员的 FEEDBACK），但前端只展示这三个 Tab 的数，不会拿它减总数。
     */
    private Map<String, Long> unreadByCategory;
}
