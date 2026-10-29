package com.smartrecruit.job.ingest;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * T148-P1②：bridge 回传结果当<b>不可信输入</b>校验的可配置开关与阈值。
 *
 * <h3>为什么所有阈值都做成配置</h3>
 * 回传数据经过用户浏览器（bridge → 扩展 → 页面），不是我们进程内产生的；
 * 平台字段格式会随采集端版本漂移，阈值写死就要为每次微调重新打包。
 * 但代码里仍给每一条一个<b>贴合真实数据</b>的兜底默认值（见各字段注释），
 * 配置缺失时行为依旧是"守得住"，而不是"零校验直接放行"。
 *
 * <h3>默认值以 2026-10-29 的 {@code smart_resume.job} 全表画像为准</h3>
 * （1627 行实测，不存在凭空设定的数字）：
 * <ul>
 *   <li>{@code sourceJobIdRegex}：BOSS 真实岗位 ID 含 {@code _ - ~}（{@code SourceJobIdExtractor}
 *        已明确"字符集必须包含 {@code _ - ~}"），所以白名单在工单的
 *        "字母数字与 -_" 基础上<b>补了 {@code ~}</b>；全表 1627 行除该集合外无任何其它字符。</li>
 *   <li>{@code allowedHosts}：真实 URL host 只有 www.zhipin.com / jobs.zhaopin.com /
 *        www.liepin.com 三种（均为白名单域的子域），0 个非 http(s)。</li>
 *   <li>{@code jdMaxChars}=200KB：真实最长 JD 4551 字符，没有任何一条会触发上界。</li>
 *   <li>{@code title/company/city} 上界 200：真实最长 66/41/7，永不误伤。</li>
 * </ul>
 */
@Data
@Component
@ConfigurationProperties(prefix = "ingest.guard")
public class IngestGuardProperties {

    /** 总开关。关掉后回传数据原样放行（退回 T148 之前的行为），仅留统计日志。默认开。 */
    private boolean enabled = true;

    /**
     * 平台岗位 ID 正则白名单（字符级）。
     *
     * <p>工单原文是"字母数字与 {@code -_}"，但实测 BOSS 真实 ID 含 {@code ~}
     * （如 {@code 8c64f66ff35537861XR529S7FFU~}），按原文会<b>误拒 6 条合法 BOSS 数据</b>，
     * 违反"不改正常入库行为"。故在工单基础上补 {@code ~} —— 全表验证除该集合外无其它字符。
     */
    private String sourceJobIdRegex = "[A-Za-z0-9_~-]";

    /** 平台岗位 ID 长度下界（含）。 */
    private int sourceJobIdMinLen = 1;

    /** 平台岗位 ID 长度上界（含）。列宽 {@code varchar(64)}，留一点余量到 160。 */
    private int sourceJobIdMaxLen = 160;

    /**
     * source_url 允许的主机白名单（按<b>后缀</b>匹配，覆盖子域）。
     * zhipin.com / liepin.com / zhaopin.com 及其任意子域（www. / jobs. / api. 等）均通过。
     */
    private List<String> allowedHosts = List.of("zhipin.com", "liepin.com", "zhaopin.com");

    /** source_url 必须是 http 或 https，其它协议一律拒绝。 */
    private boolean requireHttpScheme = true;

    /** jd_text 长度上界（字符）。建议 200KB；真实最长 4551，永不触发。越界按"脏数据"丢单条。 */
    private int jdMaxChars = 200_000;

    // 注意：这里<b>故意没有</b> jdMinChars。
    // "≥80 字符才算有 JD" 这个下界在工程里已有三处权威实现——JobIngestServiceImpl#JD_MIN_LENGTH、
    // JobServiceImpl#JD_MIN_LENGTH、DataQualityResponse#jdMinLength——而且它们同时被
    // 数据质量面板、JD 回填判据共用。再在守卫里开一个第 4 份配置，等于造第 4 个真值来源：
    // 谁改了守卫的这个值，只会让"守卫看起来有下界"而入库口径纹丝不动，属于假开关。
    // 工单要求"下界现有口径不变"，所以本类只守上界；下界继续由上述既有口径判定，不拒绝、只决定"算不算有 JD"。

    /** title 长度上界（字符）；超长截断，不拒绝（title 是展示字段，丢条代价不对等）。 */
    private int titleMaxChars = 200;

    /** company_name 长度上界（字符）；超长截断，不拒绝。 */
    private int companyMaxChars = 200;

    /** city 长度上界（字符）；超长截断，不拒绝。 */
    private int cityMaxChars = 200;

    /** salary 解析后数值区间下界（单位 K，即千元/月）。越界或解析失败 → 不写脏值、保留该条。 */
    private double salaryMinK = 0.0;

    /** salary 解析后数值区间上界（单位 K）。越界或解析失败 → 不写脏值、保留该条。 */
    private double salaryMaxK = 1000.0;

    /** title 为空 → 丢单条（必填缺失）。 */
    private boolean rejectOnMissingTitle = true;

    /** source_job_id 为空 → 丢单条（必填缺失）。 */
    private boolean rejectOnMissingSourceJobId = true;
}
