package com.smartrecruit.gateway.config;

import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 路由配置
 */
@Configuration
public class RouteConfig {

    @Bean
    public RouteLocator customRouteLocator(RouteLocatorBuilder builder) {
        return builder.routes()
                .route("user-service", r -> r
                        .path("/api/user/**")
                        .uri("lb://user-service"))
                .route("resume-service", r -> r
                        .path("/api/resume/**")
                        .uri("lb://resume-service"))
                .route("job-service", r -> r
                        .path("/api/job/**")
                        .uri("lb://job-service"))
                .route("match-service", r -> r
                        .path("/api/match/**")
                        .uri("lb://match-service"))
                .build();
    }
}