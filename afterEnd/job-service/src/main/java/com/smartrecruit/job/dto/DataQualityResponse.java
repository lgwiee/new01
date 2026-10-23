package com.smartrecruit.job.dto;

import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * T96 任务2：管理端「数据质量」卡片的响应。
 *
 * <p><b>它要回答的是一句话</b>：库里这 1306 条岗位，<b>到底有多少是"完整的"</b>。
 * 在它之前，这个问题只能回答"我查一下数据库" —— 答辩被问到很难看。
 *
 * <p><b>三个口径写死在这里（改动前先看这里）</b>：
 * <ol>
 *   <li><b>「有 JD」</b>：{@code jd_text} 非空 且 <b>字符数 ≥ jdMinLength（默认 80）</b>。
 *       用字符数（{@code CHAR_LENGTH}）不是字节数 —— utf8mb4 下一个汉字 3 字节，
 *       按字节算会把 27 个汉字当成 81，阈值形同虚设。
 *       阈值 80 是"够写清岗位职责与任职要求"的经验下界，
 *       <b>它不是从数据里推导出来的</b>，所以原样回显在 {@code jdMinLength} 里，
 *       让人知道这个数字是哪来的。
 *       <p><b>T103 换列</b>：以前量的是 {@code description}，但那一列同时存着
 *       {@code 行业：…；规模：…；招聘者：…} 标签串 —— 长标签串（实测最长 200+ 字）
 *       会被算成"有 JD"，于是面板上的数字既不代表正文数量，也和详情页看到的对不上。
 *       现在只量 {@code jd_text}。</li>
 *   <li><b>「有技能」</b>：这条岗位在 {@code job_skill} 里至少有一条记录
 *       （{@code COUNT(DISTINCT job_id)}，与验收 SQL 同口径）。</li>
 *   <li><b>统计范围</b>：只数 {@code status = 1} 的在线岗位，
 *       与 {@code /api/job/freshness-stats} 一致 —— 两个面板的岗位总数必须能互相印证。</li>
 * </ol>
 */
@Data
public class DataQualityResponse {

    /** 按采集来源分组。 */
    private List<SourceQualityRow> bySource;

    /** 可信度等级分布，键为 L1–L5（未回填的行归到 UNKNOWN）。 */
    private Map<String, Object> credibility;

    /**
     * 新鲜度三桶，<b>互斥</b>：{@code last7d} = ≤7 天，{@code last30d} = 8–30 天，
     * {@code older} = >30 天。三者之和恒等于 {@code total}。
     *
     * <p>按<b>采集时间</b> {@code created_at} 算，不用 {@code updated_at}
     * （理由见 {@code FreshnessUtils} 类注释里的 S6 事故）。
     */
    private Map<String, Object> fresh;

    /** 参与统计的岗位总数（三个来源的 jobs 之和，也等于 fresh 三桶之和）。 */
    private long total;

    /** 「有 JD」的字符数下界，原样回显，避免前端把阈值写死后与后端漂移。 */
    private int jdMinLength;

    /** 本次结果是否来自 60 秒缓存（true = 命中缓存）。验收与排障用。 */
    private Boolean cached;

    /** 缓存剩余秒数；未命中缓存时为 null。 */
    private Integer cacheTtlSeconds;

    /** 口径说明，随数据一起返回（文档没人看，接口返回天天见）。 */
    private String note;

    // ==================== T102：下架情况 ====================

    /**
     * 已下架岗位数。
     *
     * <p>口径：{@code status=0 AND offline_reason IS NOT NULL} ——
     * <b>不含</b> T78 用户投稿待审（status=0 但从未上线、没有下架原因）。
     * 那批是"还没进门"，不是"已经出门"，混在一起会让管理员以为平台大量岗位失效。
     */
    private long offlineCount;

    /** 已下架按原因分组，如 {@code [{reason:"detail_404",cnt:4}, …]}。 */
    private List<Map<String, Object>> offlineByReason;

    /** 一行 = 一个采集来源。 */
    @Data
    public static class SourceQualityRow {
        private String source;
        /** 岗位数 */
        private long jobs;
        /** 有 JD 的岗位数（T103 起口径 = {@code jd_text} 非空且字符数 ≥ {@code jdMinLength}） */
        private long withJd;
        /** 有技能标签的岗位数 */
        private long withSkills;
        /** 有 JD 占比（百分数，保留 1 位小数） */
        private double jdRate;
        /** 有技能占比（百分数，保留 1 位小数） */
        private double skillRate;
    }
}
