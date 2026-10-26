package com.smartrecruit.job.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * T117：被合并掉的另一条岗位（轻量版）。
 *
 * <p>只带"用户需要用来区分这几条"的字段，不复制整条 VO —— 这些条目只在用户点开
 * "同城还有 N 条"时才渲染，带上 welfare/description/industry 等字段纯属浪费带宽，
 * 而且详情本来就要跳 {@code /job/detail/{id}} 单独取。
 *
 * <p><b>为什么由列表接口一起返回、而不是点开时再请求</b>：同城重复组绝大多数只有 2~3 条，
 * 一起返回的体积可以忽略；点开再逐条请求会变成 N 次往返，且用户看到的展开区会先空一下。
 */
@Data
public class JobDuplicateVO {

    private Long id;

    /** 来源平台。同城重复经常是"同一家公司在不同平台各挂一条"，这个字段是主要区分依据。 */
    private String source;

    /** 原帖链接。展开后可以点进对应平台的原文。 */
    private String sourceUrl;

    /** 城市原值（含下级地区）。同城组里这一列可能不同（北京朝阳区 / 北京海淀区）。 */
    private String city;

    private String salaryRange;

    /** 平台的发布时间 —— 用来判断"哪条是更早挂出来的"。 */
    private LocalDateTime publishedAt;
}
