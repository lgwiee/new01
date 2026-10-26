package com.smartrecruit.job.client;

/**
 * 采集端详情请求失败，且<b>失败证据已知</b>（T123）。
 *
 * <h3>为什么不用裸的 {@link IllegalStateException} + 文案判断</h3>
 * T120 时判断"这条岗位没了"靠的是 {@code message.contains("NOT_FOUND")}，
 * 判断"被风控"靠的是 {@code message.contains("风控")}。当时唯一的理由是
 * "状态码在异常包装里已经拿不到了"—— 那是真的，但代价也真的发生过：
 * 采集端把 {@code message} 从"职位不存在或已下线"改成"职位不存在或已下线/暂停招聘"，
 * 文案一变，所有基于 {@code contains} 的判定都会静默改行为，不报错、不告警。
 *
 * <p>T123 开始要<b>用 404 当证据去改 job.status</b>，这个动作的风险等级
 * （改错了就是把在招岗位藏起来）不允许再押在文案上。所以把采集端信封里
 * 真正结构化的东西（{@code error.code} / {@code diagnostics.http_status}）带上来。
 *
 * <h3>为什么继承 IllegalStateException</h3>
 * 不想动现有的 {@code catch (Exception)} / {@code isJobGone(e)} / {@code isRiskControl(e)}
 * 这三条既有判定链 —— 它们都按类型 or 文案工作，子类是"零改动兼容"的唯一办法：
 * 老调用方照旧的 {@code catch} 能接住，新调用方可以用 {@code instanceof} 拿到证据。
 */
public class CollectorDetailException extends IllegalStateException {

    /** 采集端 {@code error.code}，可能为 null（响应里没给 code）。 */
    private final String code;

    /** 采集端 {@code error.diagnostics.http_status}；null = 采集端没给证据（不是 200）。 */
    private final Integer httpStatus;

    /** 采集端 {@code error.diagnostics.template}；{@code job-expired} = 已下线模板。 */
    private final String pageTemplate;

    public CollectorDetailException(String message, String code, Integer httpStatus, String pageTemplate) {
        super(message);
        this.code = code;
        this.httpStatus = httpStatus;
        this.pageTemplate = pageTemplate;
    }

    public String getCode() {
        return code;
    }

    public Integer getHttpStatus() {
        return httpStatus;
    }

    public String getPageTemplate() {
        return pageTemplate;
    }

    /** {@code code} 是否等于给定值（大小写不敏感，允许 code 为 null）。 */
    public boolean hasCode(String expected) {
        return code != null && expected != null && code.equalsIgnoreCase(expected);
    }
}
