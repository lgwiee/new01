package com.smartrecruit.job.dto;

import lombok.Data;

/**
 * 用户投稿岗位的请求体（T78 ④-1）。
 *
 * <p>字段与前端投稿表单一一对应（公司名 / 岗位名 / 薪资 / 城市 / JD 正文 / 原始链接）。
 * <b>刻意不复用 {@code IngestRequest}</b>：那条是"采集端批量入库"的语义
 * （rawText / pages / count / source 一堆采集参数），投稿只需要一条岗位的六个字段，
 * 复用会把两件事的校验口径绑在一起。
 *
 * <p>字段全部是 String（不是 {@code Integer} 薪资等）：岗位是<b>别人的招聘文案</b>，
 * "8-9K·15薪 / 面议 / 200-300元/天"这些写法都有，强类型化只会把真实值塞不进去。
 * 长度约束在 service 里逐字段校验并回明确提示，<b>不做静默截断</b>。
 */
@Data
public class JobSubmitRequest {

    /** 岗位名称（必填，≤100 —— 与 {@code job.title varchar(100)} 同宽）。 */
    private String title;

    /** 公司名称（必填，≤50 —— {@code job.company_name varchar(50)}）。 */
    private String companyName;

    /** 工作城市（必填，≤20 —— {@code job.city varchar(20)}）。 */
    private String city;

    /**
     * 薪资范围（选填，≤30 —— {@code job.salary_range varchar(30)}）。
     * 选填的理由：不少岗位只写"面议"，强行必填会逼用户编一个数字。
     */
    private String salaryRange;

    /** JD 正文（必填，≤4000），入库前走 {@code PlainTextSanitizer}。 */
    private String description;

    /**
     * 岗位原始链接（必填）：投稿与采集的区别就在"有没有出处"，
     * 管理员审核时要能点开核对。必须是 {@code http://} 或 {@code https://} 开头，≤2048。
     */
    private String sourceUrl;
}
