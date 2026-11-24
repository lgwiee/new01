package com.smartrecruit.match.dto;

import lombok.Data;

/**
 * 推荐分的四个分项（设计文档 §2：技能 40 / 薪资 20 / 城市 20 / 标题 20）。
 *
 * <p>表结构里没有为分项单列字段（契约不允许改表），所以服务端把这四个数写进
 * {@code reason} 的固定前缀，返回列表时再解析回本对象 —— 刷新页面后四项仍可见。
 */
@Data
public class ApplyQueueScoreDetail {

    private int skill;
    private int salary;
    private int city;
    private int title;
}
