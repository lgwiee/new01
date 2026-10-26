package com.smartrecruit.job.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从职位详情页 URL 里抽取<b>平台岗位 ID</b>（T116）。
 *
 * <h3>为什么要有这个东西</h3>
 * T116 之前入库判重只看 {@code md5(source_url)}（{@code JobIngestServiceImpl:151}）。
 * URL 是最容易漂的字段：同一个岗位在不同 URL 下（带 {@code ?ka=search_list_1}、翻页参数、
 * 渠道参数、{@code http}/{@code https}、尾斜杠）会被当成新岗位再插一条。
 * 而平台岗位 ID 是岗位的主键 —— 只要岗位还在，它在哪个页面、带什么参数都不会变。
 *
 * <h3>为什么按 host 识别而不是按 {@code job.source}</h3>
 * {@code source} 是<b>我们自己打的标签</b>，可能被打错（T23 之前这里无条件写死 "boss"，
 * 智联抓来的岗位被标成 boss 是一段真实发生过的历史）。host 是平台自己的域名，不会错。
 * 更实际的理由是：<b>回填脚本（SQL）与入库代码（Java）必须用同一套规则</b>，
 * 否则会出现"脚本填进去的 ID 与入库时算出来的 ID 不一致"——那种情况下判重会静默失效
 * （不报错，只是重复行继续变多），而 SQL 里最自然可用的判据就是 host + 路径，
 * 所以两侧都按 host 走。
 *
 * <h3>抽不出来就返回 null（这是设计，不是缺陷）</h3>
 * 返回 null 表示"这个来源/这种 URL 形态我认不出岗位 ID"，调用方必须<b>退回</b>
 * {@code spider_log} 的 url hash 判重 —— 老数据与未来新接入的源都靠这条兜底。
 * <b>绝不退回"URL 最后一段当 ID"</b>：那会把 {@code /job_detail/index.html} 这类
 * 通用页面当成一个共享 ID，从而把一堆不同岗位判成同一个（错误方向最坏的一类）。
 *
 * <h3>为什么每条正则都带形状约束（{8,64} / {4,20} / CC..J..）</h3>
 * 不为"多匹配几条"，而是为了"匹配错的那条代价最大"。约束不满足就不抽 ID，
 * 后果只是这一条退回 URL 判重（行为与 T116 之前一致，安全）；
 * 而放宽约束抽错的后果是<b>把两个不同岗位合成一条</b>，那是要回滚的。
 *
 * <h3>各平台的取值（以 2026-10-26 DB 实测样本为准，1509/1509 全部命中）</h3>
 * <ul>
 *   <li>zhipin：{@code https://www.zhipin.com/job_detail/<id>.html} —
 *       id 是 25~30 位的 base62 变体，<b>含 {@code _}、{@code -}、{@code ~}</b>。
 *       早期实现只认 {@code [0-9a-zA-Z]}，实测漏 183 条（例如
 *       {@code 3dc16accf051334203N_39-5FVtW}、{@code 8c64f66ff35537861XR529S7FFU~}）。</li>
 *   <li>liepin：两种路径并存 —— {@code /job/<数字>.shtml} 与 {@code /a/<数字>.shtml}。
 *       两者共用同一个数字 ID 空间（实测无任何数字同时出现在两种路径下），
 *       所以只取数字，不带路径前缀。</li>
 *   <li>zhilian：{@code jobs.zhaopin.com/CC<企业号>J<岗位号>.htm}，取整段
 *       {@code CC...J...} 作为 ID。</li>
 * </ul>
 *
 * <h3>大小写</h3>
 * 不做大小写归一。判重列 {@code job.source_job_id} 的排序规则是
 * {@code utf8mb4_0900_ai_ci}（大小写不敏感），唯一索引与 {@code =} 查询天然把
 * {@code ABC}/{@code abc} 视作同一个值，所以这里保持 URL 原样更利于溯源。
 */
public final class SourceJobIdExtractor {

    /** 列宽 {@code varchar(64)}，超过就说明正则匹配的不是岗位 ID，宁可返回 null。 */
    private static final int MAX_LENGTH = 64;

    /**
     * BOSS 直聘：{@code /job_detail/<id>.html}。
     *
     * <p>字符集必须包含 {@code _ - ~}：这三种符号在实测样本里都出现过，
     * 只写 {@code [0-9a-zA-Z]} 会漏掉 183/375 条（这就是"抽取成功率不到 50%"的真相）。
     *
     * <p>长度下界 8：挡住 {@code index} / {@code list} 这类通用页面名被当成 ID。
     */
    private static final Pattern ZHIPIN = Pattern.compile(
            "^https?://(?:[a-z0-9-]+\\.)?zhipin\\.com/job_detail/([0-9A-Za-z_~-]{8," + MAX_LENGTH + "})\\.html$",
            Pattern.CASE_INSENSITIVE);

    /**
     * 猎聘：{@code /job/<id>.shtml} 或 {@code /a/<id>.shtml}，ID 为纯数字。
     *
     * <p>长度下界 4、上界 20：实测是 8~10 位；放宽到 20 是留给位数增长，
     * 但不允许 1~3 位（那更像页码或分类号）。
     */
    private static final Pattern LIEPIN = Pattern.compile(
            "^https?://(?:[a-z0-9-]+\\.)?liepin\\.com/(?:job|a)/([0-9]{4,20})\\.shtml$",
            Pattern.CASE_INSENSITIVE);

    /**
     * 智联招聘：{@code <host>.zhaopin.com/CC<企业号>J<岗位号>.htm}。
     *
     * <p>形状约束 {@code CC[0-9A-Za-z]*J[0-9A-Za-z]+} 是刻意收紧的：
     * zhaopin 域名下还有企业页、职位列表页等 {@code .htm} 页面，
     * 不收紧就会把 {@code company/xxx.htm} 也抽出"ID"来。
     */
    private static final Pattern ZHAOPIN = Pattern.compile(
            "^https?://(?:[a-z0-9-]+\\.)?zhaopin\\.com/(CC[0-9A-Za-z]*J[0-9A-Za-z]{1,40})\\.htm$",
            Pattern.CASE_INSENSITIVE);

    private SourceJobIdExtractor() {
    }

    /**
     * 抽取平台岗位 ID。
     *
     * @param sourceUrl 职位详情页 URL（可带查询串 / 锚点 / 首尾空白）
     * @return 平台岗位 ID；抽不出返回 {@code null}（调用方退回 URL hash 判重）
     */
    public static String extract(String sourceUrl) {
        String url = stripQuery(sourceUrl);
        if (url == null) {
            return null;
        }
        String id = match(ZHIPIN, url);
        if (id == null) {
            id = match(LIEPIN, url);
        }
        if (id == null) {
            id = match(ZHAOPIN, url);
        }
        return id;
    }

    /**
     * 去掉查询串、锚点与尾斜杠，并 trim。
     *
     * <p>与 {@code JdLocateIndex#normalizeUrl} 的去参数口径一致（但这里不转小写，
     * 理由见类注释"大小写"一节）。{@code ?ka=search_list_1} 这类参数正是 T116 要治的东西，
     * 所以必须在匹配前切掉，而不是靠正则里的 {@code .*} 去容错。
     */
    private static String stripQuery(String sourceUrl) {
        if (sourceUrl == null) {
            return null;
        }
        String value = sourceUrl.trim();
        if (value.isEmpty()) {
            return null;
        }
        int cut = value.indexOf('?');
        if (cut < 0) {
            cut = value.indexOf('#');
        }
        if (cut >= 0) {
            value = value.substring(0, cut);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value.isEmpty() ? null : value;
    }

    private static String match(Pattern pattern, String url) {
        Matcher matcher = pattern.matcher(url);
        if (!matcher.matches()) {
            return null;
        }
        String id = matcher.group(1);
        if (id == null || id.isBlank() || id.length() > MAX_LENGTH) {
            return null;
        }
        return id;
    }
}
