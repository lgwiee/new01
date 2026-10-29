package com.smartrecruit.job.platform;

import lombok.Data;

/**
 * 「为这一条岗位取详情」的入参（T151）。
 *
 * <h3>为什么三个引用键都带上，而不是让调用方选一个</h3>
 * 改造前这条调用链是按平台分叉的：
 * <ul>
 *   <li>BOSS {@code per_id} 路径用 {@code security_id}（T113）——
 *       它<b>只能从搜索结果里拿到</b>，库里没有；</li>
 *   <li>猎聘直取路径用 {@code source_job_id} + 真实 {@code url}（T120）——
 *       {@code /a/<id>.shtml} 那批不带真实 url 会 404；</li>
 *   <li>智联根本没有详情端点（检索响应自带正文）。</li>
 * </ul>
 * 调用方（JD 回填编排）手上同时握着这三样东西，却要按平台选哪个传 ——
 * 那就是散落在编排层的平台判断。现在一律传齐，<b>由 scraper 自己决定用哪个</b>：
 * 这一步的平台知识只存在于各 scraper 内部。
 */
@Data
public class DetailCommand {

    /** 目标平台（规范 key）。scraper 内部一般不读它（自己就知道是谁），排障时用。 */
    private String platform;

    /** 平台岗位 ID（库里的 {@code job.source_job_id}）。 */
    private String sourceJobId;

    /** 详情页 URL（库里的 {@code job.source_url}）。猎聘用它兜住 {@code /a/} 形态。 */
    private String sourceUrl;

    /** BOSS 的加密引用（搜索结果里的 {@code security_id}）。 */
    private String securityId;

    /** 排障用的库内行 id（不参与请求，只进日志）。 */
    private Long jobId;

    public static DetailCommand of(String platform, String sourceJobId, String sourceUrl, String securityId) {
        DetailCommand cmd = new DetailCommand();
        cmd.setPlatform(platform);
        cmd.setSourceJobId(sourceJobId);
        cmd.setSourceUrl(sourceUrl);
        cmd.setSecurityId(securityId);
        return cmd;
    }
}
