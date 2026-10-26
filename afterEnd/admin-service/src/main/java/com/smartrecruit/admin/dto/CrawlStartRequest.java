package com.smartrecruit.admin.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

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

    /**
     * T108：是否让采集端<b>逐条取详情补 JD 正文</b>。默认 <b>false</b>。
     *
     * <p>为什么默认关：BOSS 列表页不带 JD，补正文要一条一条打详情接口，
     * 每条间隔 4~6 秒。一页 15 条 = 1~1.5 分钟，30 条就是 3 分钟；
     * 而且每多打一次详情就多一次撞风控的机会。把它默认开等于把采集时间放大 5 倍，
     * 用户只会觉得"系统变慢了"，不会想到是开关的锅。
     *
     * <p><b>仅 BOSS 支持</b>：智联的检索响应自带正文（T34 已接），猎聘走 raw_text 兜底。
     * 平台不是 zhipin 时传 true 会被 service 直接拒掉（400），
     * 而不是让它跑一轮再回一个 {@code aborted} —— 那样用户要等到任务结束才知道白跑。
     *
     * <p>注意：这个开关<b>不影响</b> {@link #delayMin}/{@link #delayMax}（翻页间隔），
     * 详情间隔由采集端自己的 {@code detail_delay_min/max}（默认 4.0/6.0）控制，两套参数各管一段。
     */
    private Boolean withDetail = false;

    /**
     * T115：装 {@code request} 里那些"本类根本没有"的字段。
     *
     * <h3>为什么需要它</h3>
     * 2026-10-26 实测踩到的坑：把目标条数写成了 {@code targetCount}（正确字段名是 {@code count}），
     * Jackson 默认 {@code FAIL_ON_UNKNOWN_PROPERTIES=false}，于是这个字段被<b>静默丢掉</b>，
     * 任务按默认 30 条跑完 —— 页面上看起来"成功了"，但条数完全不是要的那个数，
     * 且没有任何地方能看出入参被忽略。这种"静默走默认值"比报错难查得多。
     *
     * <p>这里不改成全局 {@code FAIL_ON_UNKNOWN_PROPERTIES=true}：那是所有服务的所有 DTO 一起变严格，
     * 前端随便多带一个字段就会全线 400。收在本 DTO 上，影响面只有这个接口。
     */
    private final Map<String, Object> unknownFields = new LinkedHashMap<>();

    /** Jackson 遇到未知字段时回调（只记录，抛异常交给 {@link #rejectUnknownFields()} 统一处理）。 */
    @JsonAnySetter
    public void captureUnknownField(String name, Object value) {
        unknownFields.put(name, value);
    }

    /** 未知字段清单。{@code @JsonIgnore} 是为了不让它出现在任何序列化结果里（本类只做入参，纯属防御）。 */
    @JsonIgnore
    public Map<String, Object> getUnknownFields() {
        return unknownFields;
    }

    /**
     * 出现未知字段就拒绝（由 service 在 {@code start()} 入口调用 → 全局异常处理器翻成 {@code code=400}）。
     *
     * <p>消息里必须同时给出三样东西，否则用户还是不知道怎么改：
     * ① 他写了哪些不认识的字段；② 这个接口认哪些字段；③ 最常被写错的那个（{@code targetCount}）该怎么写。
     */
    public void rejectUnknownFields() {
        if (unknownFields.isEmpty()) {
            return;
        }
        String hint = unknownFields.containsKey("targetCount")
                ? "条数的字段名是 count，不是 targetCount。"
                : "";
        throw new IllegalArgumentException(
                "请求包含本接口不认识的字段：" + String.join("、", unknownFields.keySet())
                        + "。" + hint
                        + "可用字段：query、city、count、pages、platform、delayMin、delayMax、withDetail");
    }
}
