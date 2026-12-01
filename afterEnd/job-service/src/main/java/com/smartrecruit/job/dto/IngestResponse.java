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

    /** 入库校验拒绝条数，尚未进入写库循环。 */
    private int guardRejected;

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

    /**
     * T158：本次<b>真实发出</b>的详情请求数（采集端 {@code pagination.detail.attempted}）。
     *
     * <p><b>为什么必须由 job-service 交出来，而不是让调用方自己数</b>：改成"采集端一次批量补"
     * 之后，Java 侧只发了一次 HTTP，那条链路上<b>再也没有"每补一条 += 1"的机会</b>。
     * 调用方（admin 的任务额度结算）如果继续按"逐条 +1"算，会记成 0 —— 那是少记，
     * 而少记的后果是额度被无成本地多花一轮。
     *
     * <p>未走搜索（粘贴导入模式 rawText）或未开带 JD 时恒为 0，老调用方读不到也不受影响。
     */
    private Integer detailAttempted;

    /** T158：其中失败的条数（{@code attempted - ok}，由采集端算好）。 */
    private Integer detailFailed;

    /** T158：采集端安全阀原文；非空 = 这一批详情被主动掐断（不是正常跑完）。 */
    private String aborted;

    /**
     * T158：首个"没拿到正文"的岗位错误码（采集端写在 item 的 {@code jd_error}）。
     *
     * <p>与 {@link #aborted} 的区别：{@code aborted} 是整批结论，这个是单条症状。
     * T157 把它透到 admin 的 {@code error_message} 时只能从 admin 那条逐条链路里捞，
     * 现在批量链路也有同一个信息来源了。
     */
    private String firstJdError;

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
