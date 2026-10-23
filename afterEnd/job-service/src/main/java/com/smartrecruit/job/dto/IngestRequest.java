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

    // ==================== T108：带 JD 采集（withDetail） ====================

    /**
     * 是否让采集端<b>逐条取详情补 JD 正文</b>。
     *
     * <p><b>默认必须是 false</b>：BOSS 列表页不带 JD，补正文要一条一条打详情接口，
     * 每条间隔 4~6 秒 —— 一页 15 条就是 1~1.5 分钟，比不补慢 5 倍以上，
     * 而且每多打一次详情就多一次撞风控的机会。绝不能默认开。
     *
     * <p>只有 {@code platform=boss/zhipin} 支持：智联的检索响应自带正文，
     * 猎聘走 raw_text 兜底，给它们开这个开关采集端会直接回
     * {@code aborted="with_detail 仅支持 BOSS(zhipin)"}。
     */
    private Boolean withDetail = false;

    /**
     * 详情请求的间隔下限/上限（秒），null = 不传，用采集端默认 4.0 / 6.0。
     *
     * <p>注意这跟 {@link #delayMin}/{@link #delayMax} <b>不是一回事</b>：
     * 那两个管的是<b>翻页</b>间隔，这两个管的是<b>页内逐条详情</b>的间隔。
     * 两套参数各管一段，不要合并。
     */
    private Double detailDelayMin;

    /** 详情请求的间隔上限（秒），null = 用采集端默认 6.0 */
    private Double detailDelayMax;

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
