package com.smartrecruit.job.company;

/**
 * 降级实现：永远返回"无法核验"。
 *
 * <p>它在两种情况下生效：① 配置 {@code smart-recruit.company-verify.enabled=false}；
 * ② 机器上没装 {@code tyc} / 没登录天眼AI。
 *
 * <p><b>它不是占位符，是一个真实的产品状态。</b>系统在没有任何外部凭证的机器上
 * 必须能完整跑起来：可疑度分级照常算、列表页照常出、岗位照常投递，
 * 只是"工商主体"这一栏显示"未核验"。把外部依赖做成可选加强项而不是必须项，
 * 是这个模块唯一重要的架构决定。
 */
public class NoopCompanyVerifier implements CompanyVerifier {

    @Override
    public CompanyVerification verify(String companyName) {
        return CompanyVerification.unavailable(companyName, CompanyVerifyConstants.NOTE_NO_CREDENTIAL);
    }
}
