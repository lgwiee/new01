package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 待补 JD 的岗位（T112/B 的取数结果）。
 *
 * <p><b>为什么不直接复用 {@code Job} 实体</b>：回填只需要 6 个字段 + 一个"现有 JD 有多长"，
 * 而 {@code Job} 有 20 多列，其中 {@code raw_text}（平均 2.6KB）和 {@code jd_text}
 * 恰恰是本单要<b>判断有没有</b>的那一列 —— 把整段正文拉回来只为算个长度，纯属白传。
 *
 * <p>{@link #jdLen} 由 SQL 的 {@code CHAR_LENGTH(IFNULL(jd_text,''))} 算出：
 * 按字符不按字节（utf8mb4 下一个汉字 3 字节，按字节算阈值就形同虚设），
 * 且 {@code IFNULL} 保证 NULL 与空串都得到 0，调用方不用再判空。
 */
@Data
public class JdBackfillTarget {

    private Long id;

    /** 来源：boss / zhilian / liepin。决定去哪个平台的采集链路取数。 */
    private String source;

    /** 岗位标题 —— 回填时作为采集端的搜索关键词（BOSS 的搜索只认关键词，不认 URL）。 */
    private String title;

    /** {@code job.city} 原值，可能带区县后缀（如「广州黄埔区」），调用方要自己切一级城市。 */
    private String city;

    /** 公司名 —— 标题重搜未命中时的第二个关键词。 */
    private String companyName;

    /** 职位详情页 URL，也是与采集端返回结果<b>对暗号</b>的唯一凭据。 */
    private String sourceUrl;

    /** 库里现有 {@code jd_text} 的字符数；0 = 没有。 */
    private Integer jdLen;
}
