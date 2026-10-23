package com.smartrecruit.job.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 用户标注行为统计（T107，表 {@code user_report_stat}）。
 *
 * <p><b>每用户一行</b>（主键 {@code user_id}），不是每天一行 —— 它承载的是"当前状态"：
 * 今天的已用条数（{@code report_count} + {@code day}）、当前连续恶意天数
 * （{@code malicious_days}）、封禁截止（{@code banned_until}）。
 * 连续天数本身就是跨天的状态，天然属于"每用户一行"。
 *
 * <p><b>每日重置不用定时任务</b>：读的时候若 {@code day != CURDATE()} 就把
 * {@code report_count} 归零并推进 {@code day}。定时任务需要额外的调度线程与
 * "今天到底跑没跑"的观测，而这里读一次顺手重置，语义一样且没有额外的失败模式。
 */
@Data
@TableName("user_report_stat")
public class UserReportStat {

    /** 与 sys_user.id 同一个值；由应用层写入，不用自增。 */
    @TableId(value = "user_id", type = IdType.INPUT)
    private Long userId;

    /** 本行 {@code reportCount} 所属的统计日。 */
    @TableField("day")
    private LocalDate day;

    /** 当日上报数（{@code day} 变化时归零）。 */
    @TableField("report_count")
    private Integer reportCount;

    /**
     * 最近一段<b>连续</b>被判恶意的自然日天数。
     *
     * <p>断一天即清零 —— 计算方式是"取该用户所有恶意驳回的 {@code DISTINCT DATE(reviewed_at)}，
     * 从最近一天往前逐日数"，中间缺一天就停（见 {@code JobOfflineReportServiceImpl#countMaliciousStreak}）。
     * 这个字段只是那次计算结果的<b>缓存</b>，真相永远在明细表里。
     */
    @TableField("malicious_days")
    private Integer maliciousDays;

    /**
     * 标注功能封禁截止时间。
     *
     * <p>三态：{@code null} = 未封禁；当天 23:59:59 = 当日禁止（第 3 次恶意起）；
     * {@code 9999-12-31 23:59:59} = 永久（第 4 次恶意）。
     * 管理端可手工清空 —— 工单明确"申诉不做，但 banned_until 要能被管理员手工清掉"。
     */
    @TableField("banned_until")
    private LocalDateTime bannedUntil;

    /** 最后一次写入时刻（DB 的 ON UPDATE 维护，应用侧不主动写）。 */
    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
