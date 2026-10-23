package com.smartrecruit.admin.dto;

import lombok.Data;

/**
 * 启动一次采集任务。
 * 前端调用 {@code POST /api/admin/spider/start}。
 *
 * <h3>T101：入参从「页数」改为「条数」</h3>
 * 页数是手段，条数才是用户要的东西。而且"一页多少条"是平台决定的
 * （BOSS 15 / 智联 20 / 猎聘 40），让用户自己把"我要 100 条"换算成"填几页"，
 * 等于把平台实现细节摊给用户 —— 用户填 5 页，在 BOSS 上拿 75 条、在猎聘上原本该拿 200 条，
 * 而改造前因为 count 被写死成 15，实际都是 15×页数。
 *
 * <h3>{@link #count} 与 {@link #pages} 的兼容规则（别乱改）</h3>
 * <ol>
 *   <li><b>只传 count</b>：按 count 换算页数（{@code ceil(count / 平台单页条数)}，上限 5）；</li>
 *   <li><b>只传 pages</b>（旧前端）：保持旧语义，目标条数 = {@code pages × 平台单页条数}；</li>
 *   <li><b>两个都不传</b>：按默认 30 条处理。</li>
 * </ol>
 * 两个都传时以 {@link #count} 为准（新前端两者都会带，pages 只是为了旧版本兼容）。
 *
 * <p>⚠️ {@link #count} 的默认值刻意是 {@code null} 而不是 30：
 * 如果写成 {@code = 30}，旧前端只传 {@code pages=5} 的请求会被 30 覆盖 ——
 * 那是行为回退，不是兼容。默认 30 由 service 在"两者都没传"时给出。
 */
@Data
public class CrawlStartRequest {

    /** 搜索关键词，必填，如 Java */
    private String query;

    /** 城市，如 武汉、广州。不传则用平台默认城市 */
    private String city;

    /**
     * 目标条数（T101，推荐使用）：1–100。
     * 它只是**目标上限**——实际能拿多少取决于该城市该关键词的岗位库存与平台风控。
     */
    private Integer count;

    /**
     * 采集页数，1–5。<b>兼容字段</b>：只在没有 {@link #count} 时生效。
     *
     * <p>默认值刻意是 {@code null}（不是 1）：只有这样 service 才能区分
     * "旧前端传了 pages=1" 与 "新旧都没传"，后者按 T101 的新默认 30 条处理。
     *
     * <p>注意"每页条数"不是固定 15：BOSS 15 / 智联 20 / 猎聘 40，
     * 见 {@code CrawlTaskServiceImpl#PLATFORM_PAGE_SIZE}。
     */
    private Integer pages;

    /**
     * 采集平台。
     * 取值：zhipin（BOSS 直聘）/ zhilian（智联招聘）/ liepin（猎聘）。
     * 默认 zhipin，保持旧行为（不给值时仍走 BOSS 直聘，不破坏既有调用方）。
     */
    private String platform = "zhipin";

    /**
     * 页间停顿的下限秒数，默认 3.0。
     * 本机曾因高频采集触发过 BOSS 风控（code 36），默认值刻意保守。
     */
    private Double delayMin = 3.0;

    /** 页间停顿的上限秒数，默认 5.0 */
    private Double delayMax = 5.0;
}
