package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 岗位采集入库请求。
 *
 * <p>支持两种模式，由 rawText 是否为空决定：
 * <ul>
 *   <li><b>采集模式</b>：只给 query/city 等条件，服务端去调 Python 采集端抓取。
 *       参数与采集端 FastAPI 的 /api/jobs/search 保持一致。</li>
 *   <li><b>导入模式</b>：给 rawText（管理端大盘里手工粘贴的爬取结果文本），
 *       跳过一次网络采集，直接把文本里的 JSON 清洗入库。此模式下 query 可为空。</li>
 * </ul>
 */
@Data
public class IngestRequest {

    /** 搜索关键词。采集模式必填；导入模式忽略 */
    private String query;

    /** 城市，如 长沙、北京 */
    private String city;

    /** 薪资档位，仅支持平台固定区间：3K以下/3-5K/5-10K/10-20K/20-50K/50K以上 */
    private String salary;

    /** 经验要求，如 应届生、1-3年、3-5年 */
    private String experience;

    /** 学历要求，如 大专、本科 */
    private String education;

    /** 连续抓取页数，1-5，每页平台固定 15 条 */
    private Integer pages = 1;

    /** 最多入库条数，在已抓取结果上截断 */
    private Integer count = 15;

    /**
     * 翻页最小间隔秒数，默认 3.0。
     * 本机曾因高频采集触发过 BOSS 风控（code 36 ACCOUNT_RISK），
     * 所以默认值比采集端原来的 2.0 更大，宁可慢也不要被限。
     */
    private Double delayMin = 3.0;

    /** 翻页最大间隔秒数，默认 5.0 */
    private Double delayMax = 5.0;

    /**
     * 手工导入的原始文本。非空时进入导入模式，忽略 query/city 等采集参数。
     * 文本可以是纯 JSON 数组，也可以混着命令行输出——服务端会自动截取
     * 第一个 '[' 到最后一个 ']' 之间的内容再解析。
     */
    private String rawText;

    // ==================== T23/P3：多数据源 ====================

    /**
     * 采集平台：boss / zhilian。<b>默认 boss</b> —— 既有调用方不传这个字段时
     * 行为与 T23 之前完全一致。
     *
     * <p><b>如实说明当前状态：</b>采集端 {@code /api/jobs/search} 目前<b>不接受
     * platform 参数</b>（api_server.py 里没有这个入参）。这里仍然把它透传过去，
     * 因为 FastAPI 会忽略未声明的 query 参数，透传是安全的；等采集端支持了，
     * Java 侧不需要再改一行。
     */
    private String platform = "boss";

    /**
     * 入库时写入 job.source 的来源标识，默认跟随 platform。
     *
     * <p>为什么两个字段分开：platform 是"去哪个平台抓"，source 是"这条数据算谁的"。
     * 正常情况下二者相同，但导入模式下（粘贴 JSON）没有"平台"可言，
     * 必须能单独指定 source —— 否则智联的数据会被写成 boss，
     * 那是需求书明令禁止的"来源造假"。
     */
    private String source;
}
