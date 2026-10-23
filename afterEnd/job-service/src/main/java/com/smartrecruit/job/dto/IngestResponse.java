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
}
