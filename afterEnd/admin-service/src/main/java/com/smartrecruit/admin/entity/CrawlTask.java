package com.smartrecruit.admin.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 采集任务。
 *
 * <p>为什么要单独一张表：spider_log 只存 URL 指纹用于去重，没有任何"任务"的概念，
 * 撑不起管理端的任务列表和启停操作。这里记录一次采集的意图（关键词、城市、页数）
 * 与结果（拉取/新增/重复/失败条数），前端任务监控页读的就是它。
 */
@Data
@TableName("crawl_task")
public class CrawlTask {

    /** 运行中 */
    public static final int STATUS_RUNNING = 0;
    /** 成功 */
    public static final int STATUS_SUCCESS = 1;
    /** 失败 */
    public static final int STATUS_FAILED = 2;
    /** 被手动停止 */
    public static final int STATUS_STOPPED = 3;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 搜索关键词 */
    @TableField("query")
    private String query;

    private String city;

    /**
     * 采集平台（zhipin / zhilian / liepin）。
     *
     * <p>2026-10-21 新增：原来任务表不记平台，采集记录里看不出这条任务是抓哪个站的，
     * 出问题也没法按平台排查。DB 列同时补了 platform（默认 zhipin，旧数据不炸）。
     */
    private String platform;

    /** 计划采集页数（T101 起由目标条数换算而来；保留这一列是为了兼容旧代码与事后排查"为什么只跑了 N 页"） */
    private Integer pages;

    /**
     * 目标条数（T101）：用户这次想要的上限，1–100。
     *
     * <p>为什么单独存一列而不从 pages 反推：pages 是换算结果，同一组 pages
     * 在不同平台对应的条数完全不同（BOSS 15/页、智联 20/页、猎聘 40/页）。
     * 只存 pages 的话，"用户当时要多少条"这个信息就永久丢了。
     *
     * <p>列默认 15：与旧数据口径一致（旧逻辑固定 15 条/页），
     * 所以历史任务看起来是"目标 15 条"，不会假装它们当初就有目标条数的概念。
     */
    @TableField("target_count")
    private Integer targetCount;

    /** 0=运行中, 1=成功, 2=失败, 3=已停止 */
    private Integer status;

    private Integer fetched;

    private Integer inserted;

    private Integer duplicated;

    private Integer failed;

    /**
     * T108：这次任务是否开了「带 JD 采集」（BOSS 详情补正文）。
     *
     * <p>落库而不是靠前端记着：任务跑完、页面刷新、换个人来看，
     * 都得能回答"这批 JD 是哪次任务抓的"。DB 列 {@code with_detail}
     * TINYINT NOT NULL DEFAULT 0，旧数据自动是 0（那时确实没有这个概念）。
     */
    @TableField("with_detail")
    private Integer withDetail;

    /**
     * T108：本次新增岗位里，{@code jd_text} 非空的条数。
     *
     * <p>为什么必须单独一列：只开 {@link #inserted} 是看不出带 JD 采集有没有成效的 ——
     * 详情全失败时岗位照样入库，inserted 照样是 15，任务照样显示"成功"，
     * 但 JD 覆盖率一点没涨。这是静默失败，必须在任务列表上直接暴露成数字。
     *
     * <p>注意它不是 {@link #inserted} 的子集计数那么简单：重复跳过的行不计入
     * （那批早就入过库，算进来会让这个数虚高）。
     */
    /** T124：本次把 JD 补进「已有岗位」的条数（与「新增带 JD」分开记）。 */
    @TableField("backfilled_jd_count")
    private Integer backfilledJdCount;

    @TableField("with_jd_count")
    private Integer withJdCount;

    /** 失败或中断原因，成功时为 null */
    @TableField("error_message")
    private String errorMessage;

    @TableField("started_at")
    private LocalDateTime startedAt;

    @TableField("finished_at")
    private LocalDateTime finishedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    /** 状态中文描述，给前端直接展示 */
    public String getStatusText() {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case STATUS_RUNNING -> "运行中";
            case STATUS_SUCCESS -> "成功";
            case STATUS_FAILED -> "失败";
            case STATUS_STOPPED -> "已停止";
            default -> "未知";
        };
    }
}
