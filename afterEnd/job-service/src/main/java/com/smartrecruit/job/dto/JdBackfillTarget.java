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

    /**
     * 平台岗位 ID（T116 的 {@code job.source_job_id}，T120 起回填要用它）。
     *
     * <p><b>为什么回填需要它</b>：BOSS 的 {@code security_id} 只存在于<b>搜索结果</b>里，
     * 所以 BOSS 这条必须先搜再取详情；而猎聘的详情页是可以<b>按 job_id 直接点开</b>的
     * （{@code /job/<id>.shtml}），这个 id 就在库里 —— 有它就不必再搜一次。
     *
     * <p>T116 已把猎聘行的这一列 100% 回填（实测 659/659 非空），所以猎聘走直取是稳的；
     * 万一某行是 NULL，调用方会退回从 {@code source_url} 里抽。
     */
    private String sourceJobId;

    /**
     * BOSS 的加密岗位引用（T163 的 {@code job.security_id}，实测 224~332 字符，列 varchar(512)）。
     *
     * <p><b>为什么回填需要它</b>：BOSS 的详情接口只认这一串（不是 {@code source_job_id}，
     * 也不是 URL 里那串）。T163 之前它<b>只能从搜索结果里拿到</b>，所以 BOSS 必须先搜
     * （一次搜索 = 一次翻页额度）—— 而"搜不搜得到"是平台决定的：
     * 实测三批 updated 4/1/0、notFound 15/18/19，命中率约 13%。
     * 现在入库时把它存进 {@code job.security_id}，有值的行就可以<b>一条搜索都不发</b>。
     *
     * <p><b>为 NULL 是常态，不是脏数据</b>：猎聘/智联没有这个字段；boss 的存量行
     * （T163 之前入库的）也全是 NULL —— 它们要等下一次采集被"命中"时才补上。
     * 所以编排层必须两条路都留着：有值走直连，没值走老路（标题/公司重搜）。
     */
    private String securityId;

    /** 库里现有 {@code jd_text} 的字符数；0 = 没有。 */
    private Integer jdLen;
}
