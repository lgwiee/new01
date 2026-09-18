package com.smartrecruit.job.company;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 一次工商主体核验的结果。
 *
 * <p>它同时承担两个角色：{@link CompanyVerifier} 的返回模型，以及
 * {@code /api/job/{jobId}/credibility} 响应里的 {@code companyVerification} 段。
 * 刻意不拆成两个类 —— 拆了就得写两遍转换，而转换是只增不减的维护成本。
 *
 * <p><b>最关键的一个字段是 {@code status}：</b>
 * 它必须把"查无此企业"（工商库里真没有）和"无法核验"（我们没查成）分开。
 * 合成一个"没查到"会让用户以为公司有问题，而实际上可能只是没登录天眼AI。
 * 这是 T29 与 T19 一致的那条不对称原则：<b>只允许信息不足降档，
 * 绝不允许把"没证据"当成"有假"。</b>
 */
public class CompanyVerification {

    /** 库内公司名（原样）。 */
    private String companyName;

    /** 结论码，取值见 {@link CompanyVerifyConstants}。永不为 null。 */
    private String status = CompanyVerifyConstants.STATUS_UNCHECKED;

    /** 结论中文标签。 */
    private String statusLabel = CompanyVerifyConstants.LABEL_UNCHECKED;

    /** 锚定到的工商全名。未核验时为 null。 */
    private String matchedName;
    private String creditCode;
    private String regStatus;
    private String staffNumRange;
    private String legalPerson;
    private String establishedAt;
    private String regCapital;

    /** 经营范围摘要（截断）。用于支撑劳务派遣牌照判定。 */
    private String businessScopeExcerpt;

    /** 是否持有劳务派遣 / 职业中介牌照。 */
    private boolean staffingLicense;

    /** 命中的牌照关键词。 */
    private List<String> staffingTerms = new ArrayList<>();

    /** 判定证据：经营范围里「许可项目」那一段的原文。 */
    private String licenseEvidence;

    /** 数据来源，如 tyc-cli。 */
    private String source;

    /** 核验时刻。 */
    private LocalDateTime checkedAt;

    /** 本次结果是否来自缓存（true = 没消耗额度）。 */
    private boolean fromCache;

    /** 锚定时命中的候选家数。>1 说明同名/同前缀主体很多。 */
    private int candidateCount;

    /** 是否候选不唯一（结论需带保留）。 */
    private boolean ambiguous;

    /** 选中该主体的理由。可独立复核。 */
    private String matchReason;

    /** 给用户看的一句话说明。额度报错原文放在这里。 */
    private String note;

    /**
     * 原始响应摘录。<b>只存需要的字段拼接，不存完整响应体</b>——
     * 一次登记响应几 KB，全存会把缓存表撑到没意义。
     * 作用是让复核的人不用重跑一次 CLI 就能看到当时的原始值。
     */
    private String rawExcerpt;

    /** 岗位公司名与工商全名是否差异过大。 */
    private boolean nameMismatch;

    /** 工商规模与岗位声称规模是否跨两档以上不符。 */
    private boolean staffSizeMismatch;

    public String getCompanyName() {
        return companyName;
    }

    public void setCompanyName(String companyName) {
        this.companyName = companyName;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
        this.statusLabel = CompanyVerifyConstants.labelOf(status);
    }

    public String getStatusLabel() {
        return statusLabel;
    }

    public String getMatchedName() {
        return matchedName;
    }

    public void setMatchedName(String matchedName) {
        this.matchedName = matchedName;
    }

    public String getCreditCode() {
        return creditCode;
    }

    public void setCreditCode(String creditCode) {
        this.creditCode = creditCode;
    }

    public String getRegStatus() {
        return regStatus;
    }

    public void setRegStatus(String regStatus) {
        this.regStatus = regStatus;
    }

    public String getStaffNumRange() {
        return staffNumRange;
    }

    public void setStaffNumRange(String staffNumRange) {
        this.staffNumRange = staffNumRange;
    }

    public String getLegalPerson() {
        return legalPerson;
    }

    public void setLegalPerson(String legalPerson) {
        this.legalPerson = legalPerson;
    }

    public String getEstablishedAt() {
        return establishedAt;
    }

    public void setEstablishedAt(String establishedAt) {
        this.establishedAt = establishedAt;
    }

    public String getRegCapital() {
        return regCapital;
    }

    public void setRegCapital(String regCapital) {
        this.regCapital = regCapital;
    }

    public String getBusinessScopeExcerpt() {
        return businessScopeExcerpt;
    }

    public void setBusinessScopeExcerpt(String businessScopeExcerpt) {
        this.businessScopeExcerpt = businessScopeExcerpt;
    }

    public boolean isStaffingLicense() {
        return staffingLicense;
    }

    public void setStaffingLicense(boolean staffingLicense) {
        this.staffingLicense = staffingLicense;
    }

    public List<String> getStaffingTerms() {
        return staffingTerms;
    }

    public void setStaffingTerms(List<String> staffingTerms) {
        this.staffingTerms = staffingTerms == null ? new ArrayList<>() : staffingTerms;
        this.staffingLicense = !this.staffingTerms.isEmpty();
    }

    public String getLicenseEvidence() {
        return licenseEvidence;
    }

    public void setLicenseEvidence(String licenseEvidence) {
        this.licenseEvidence = licenseEvidence;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public LocalDateTime getCheckedAt() {
        return checkedAt;
    }

    public void setCheckedAt(LocalDateTime checkedAt) {
        this.checkedAt = checkedAt;
    }

    public boolean isFromCache() {
        return fromCache;
    }

    public void setFromCache(boolean fromCache) {
        this.fromCache = fromCache;
    }

    public int getCandidateCount() {
        return candidateCount;
    }

    public void setCandidateCount(int candidateCount) {
        this.candidateCount = candidateCount;
    }

    public boolean isAmbiguous() {
        return ambiguous;
    }

    public void setAmbiguous(boolean ambiguous) {
        this.ambiguous = ambiguous;
    }

    public String getMatchReason() {
        return matchReason;
    }

    public void setMatchReason(String matchReason) {
        this.matchReason = matchReason;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public String getRawExcerpt() {
        return rawExcerpt;
    }

    public void setRawExcerpt(String rawExcerpt) {
        this.rawExcerpt = rawExcerpt;
    }

    public boolean isNameMismatch() {
        return nameMismatch;
    }

    public void setNameMismatch(boolean nameMismatch) {
        this.nameMismatch = nameMismatch;
    }

    public boolean isStaffSizeMismatch() {
        return staffSizeMismatch;
    }

    public void setStaffSizeMismatch(boolean staffSizeMismatch) {
        this.staffSizeMismatch = staffSizeMismatch;
    }

    /** 是否真正拿到过工商数据。false 时不该产生任何扣分信号。 */
    public boolean hasRegistryData() {
        return CompanyVerifyConstants.STATUS_VERIFIED.equals(status)
                || CompanyVerifyConstants.STATUS_ABNORMAL.equals(status)
                || CompanyVerifyConstants.STATUS_STAFFING.equals(status);
    }

    /** 未核验的空白结果。默认状态，不消耗任何额度。 */
    public static CompanyVerification unchecked(String companyName) {
        CompanyVerification v = new CompanyVerification();
        v.setCompanyName(companyName);
        v.setStatus(CompanyVerifyConstants.STATUS_UNCHECKED);
        return v;
    }

    /**
     * 无法核验的结果。{@code note} 里写清为什么（无凭证 / 超时 / 限流 / 匿名名）。
     *
     * <p>这个结果在评估器里只对应一条 {@code VERIFY_UNAVAILABLE}（0 分），
     * <b>绝不扣分</b>。
     */
    public static CompanyVerification unavailable(String companyName, String note) {
        CompanyVerification v = new CompanyVerification();
        v.setCompanyName(companyName);
        v.setStatus(CompanyVerifyConstants.STATUS_UNKNOWN);
        v.setNote(note);
        return v;
    }
}
