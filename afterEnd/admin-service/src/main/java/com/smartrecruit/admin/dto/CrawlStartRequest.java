package com.smartrecruit.admin.dto;

import lombok.Data;

/**
 * 启动一次采集任务。
 * 前端调用 POST /api/admin/spider/start。
 */
@Data
public class CrawlStartRequest {

    /** 搜索关键词，必填，如 Java */
    private String query;

    /** 城市，如 武汉、广州。不传则用平台默认城市 */
    private String city;

    /** 采集页数，1-5。每页平台固定 15 条 */
    private Integer pages = 1;

    /**
     * 页间停顿的下限秒数，默认 3.0。
     * 本机曾因高频采集触发过 BOSS 风控（code 36），默认值刻意保守。
     */
    private Double delayMin = 3.0;

    /** 页间停顿的上限秒数，默认 5.0 */
    private Double delayMax = 5.0;
}
