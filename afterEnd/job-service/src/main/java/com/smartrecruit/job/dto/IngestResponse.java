package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 岗位采集入库结果统计。
 */
@Data
public class IngestResponse {

    /** 从采集端拉取到的条数 */
    private Integer fetched;

    /** 新入库条数 */
    private Integer inserted;

    /** 因重复而跳过的条数 */
    private Integer duplicated;

    /**
     * T112/A：判重命中、但本次带了 JD 而库里该行还没有，于是<b>只补写 JD</b> 的条数。
     *
     * <p><b>为什么必须与 {@link #inserted} 分开</b>：这两件事的后果完全不同 ——
     * {@code inserted} 会新增行、写 spider_log、进推荐池；{@code backfilled} 只改三列
     * （{@code jd_text / jd_source / last_seen_at}），<b>不产生新行</b>。
     * 混在一起会让"本轮新增岗位数"虚高，而 {@code job} 表行数没变 ——
     * 对不上账的数字比没有数字更糟。
     *
     * <p>与 {@link #withJd} 的关系：{@code withJd} 只统计<b>新增</b>且带 JD 的
     * （T108 口径，未改），{@code backfilled} 统计<b>老岗位补 JD</b> 的。
     * 一轮采集里两者可以同时大于 0，也可以只有一个大于 0。
     */
    private Integer backfilled;

    /** 入库失败条数 */
    private Integer failed;

    /**
     * 本次实际写入的条数（等于 inserted）。
     * 前端 Dashboard 导入后提示"已提交清洗，共 N 条"用的就是它，
     * 所以单独给一个语义直白的字段，前端不用去猜 fetched/inserted 的区别。
     */
    private Integer count;

    /**
     * T108：本次<b>新增</b>的岗位里，{@code jd_text} 非空的有多少条。
     *
     * <p>为什么单独给一个数：管理端开了「带 JD 采集」之后，只看 inserted 是看不出
     * 到底抓没抓到 JD 的 —— 采集端可能一条详情都没成功（风控/缺 security_id），
     * 而岗位本身照样入库，inserted 照样是 15。那样任务看起来"成功"，
     * 实际 JD 覆盖率一点没涨，属于最难看出来的静默失败。
     *
     * <p>口径：只统计<b>本次新增</b>的行（重复跳过的不算），且按
     * {@code jd_text} 非空计 —— 与数据质量卡片「有 JD」的口径在数据层面上一致。
     */
    private Integer withJd;

    public IngestResponse() {
    }

    public IngestResponse(Integer fetched, Integer inserted, Integer duplicated, Integer failed) {
        this.fetched = fetched;
        this.inserted = inserted;
        this.duplicated = duplicated;
        this.failed = failed;
        this.count = inserted;
    }

    public IngestResponse(Integer fetched, Integer inserted, Integer duplicated, Integer failed, Integer withJd) {
        this(fetched, inserted, duplicated, failed);
        this.withJd = withJd;
    }

    /**
     * T112：带上 {@code backfilled} 的完整构造。
     *
     * <p>旧的两个构造<b>保留不动</b>：{@code /api/jobs/ingest} 的返回结构是既有契约，
     * 少一个字段比多一个字段危险得多（前端已经按 fetched/inserted/duplicated/failed/count
     * 读了一年多）。新增字段只是多一个 key，老调用方读不到它也不会坏。
     */
    public IngestResponse(Integer fetched, Integer inserted, Integer duplicated, Integer failed,
                          Integer withJd, Integer backfilled) {
        this(fetched, inserted, duplicated, failed, withJd);
        this.backfilled = backfilled;
    }
}
