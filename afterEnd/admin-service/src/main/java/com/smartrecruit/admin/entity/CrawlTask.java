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
