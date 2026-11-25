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
 * 仅使用审计的服务添加 `spring-boot-starter-aop`。common 的 AOP 依赖用于编译，
 * 由各服务按需引入，未引入的进程无需注册审计切面和 Mapper。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.aspectj.lang.annotation.Aspect")
@MapperScan(
    basePackages = "com.smartrecruit",
    annotationClass = org.apache.ibatis.annotations.Mapper.class
)
public class AdminAuditConfig {
}
