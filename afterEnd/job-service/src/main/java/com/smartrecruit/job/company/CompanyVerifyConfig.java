package com.smartrecruit.job.company;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 核验器的条件装配。
 *
 * <p>两个 Bean 的先后顺序<b>是有意的</b>：同一个配置类里的 {@code @Bean} 方法
 * 按声明顺序注册，所以 {@code tycCliCompanyVerifier} 先注册；当开关为 true 时，
 * 后面那个带 {@code @ConditionalOnMissingBean} 的 {@link NoopCompanyVerifier}
 * 就会因为"已经有了一个 CompanyVerifier"而不注册。
 *
 * <p>如果两个都注册了，启动时会因为按类型注入发现两个候选而直接
 * {@code NoUniqueBeanDefinitionException} 报错 —— 也就是说这个装配是
 * <b>启动即自检</b>的，不会悄悄降级。
 */
@Configuration
public class CompanyVerifyConfig {

    /**
     * 启用真实核验时才装配。开关：{@code smart-recruit.company-verify.enabled=true}。
     */
    @Bean
    @ConditionalOnProperty(prefix = "smart-recruit.company-verify", name = "enabled", havingValue = "true")
    public CompanyVerifier tycCliCompanyVerifier(CompanyVerifyProperties properties) {
        return new TycCliCompanyVerifier(new TycCliRunner(properties));
    }

    /** 兜底：没有启用真实核验时，系统仍完整可用，只是"工商主体"一栏恒为未核验。 */
    @Bean
    @ConditionalOnMissingBean(CompanyVerifier.class)
    public CompanyVerifier noopCompanyVerifier() {
        return new NoopCompanyVerifier();
    }
}
