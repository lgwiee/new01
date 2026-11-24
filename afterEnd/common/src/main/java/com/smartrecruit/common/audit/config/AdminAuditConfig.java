package com.smartrecruit.common.audit.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Configuration;

/**
 * 为「装了 AOP」的服务统一注册 {@code com.smartrecruit} 下的 {@code @Mapper} 接口（T217/T220）。
 *
 * <p>T220：这里必须扫整个 {@code com.smartrecruit} 并显式限定 {@code annotationClass = @Mapper}。
 * 只扫审计包会产生 {@code MapperScannerConfigurer}，让 MyBatis 自动扫描兜底整体失效，
 * 各服务自己的 Mapper 就都不会注册了。
 *
 * <p>为什么加 {@code @ConditionalOnClass}：common 被五个服务依赖，
 * 其中 user / resume 并不在本次授权范围内，也没有需要审计的端点。
 * 本单只给 admin / job / match 三服务的 pom 加 {@code spring-boot-starter-aop}；
 * common 自己的 aop 依赖是 provided（仅用于编译切面），不会传递给下游。
 * 于是只有这三个服务 classpath 上有 {@code org.aspectj.lang.annotation.Aspect}，
 * 本配置与切面才会在它们的 Spring 上下文里生效 —— 不碰另外两个服务的运行期行为。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.aspectj.lang.annotation.Aspect")
@MapperScan(
    basePackages = "com.smartrecruit",
    annotationClass = org.apache.ibatis.annotations.Mapper.class
)
public class AdminAuditConfig {
}
