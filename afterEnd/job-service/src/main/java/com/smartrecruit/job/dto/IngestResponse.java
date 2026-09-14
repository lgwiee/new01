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

    public IngestResponse() {
    }

    public IngestResponse(Integer fetched, Integer inserted, Integer duplicated, Integer failed) {
        this.fetched = fetched;
        this.inserted = inserted;
        this.duplicated = duplicated;
        this.failed = failed;
        this.count = inserted;
    }
}
