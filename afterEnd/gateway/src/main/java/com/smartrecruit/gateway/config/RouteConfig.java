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
                .route("admin-service", r -> r
                        .path("/api/admin/**")
                        .uri("lb://admin-service"))
                // T16/P3 求职管理面：投递流水线与经历素材库都落在 match-service。
                // 为什么不新开一个服务：这两个功能要读 match_record（来源匹配）与
                // resume_work_experience（草稿取材），而这两块数据 match-service 已经在直读了；
                // 拆新服务只会多一个 Nacos 实例和一堆 Feign，换不来任何解耦收益。
                .route("match-application", r -> r
                        .path("/api/application/**")
                        .uri("lb://match-service"))
                .route("match-story", r -> r
                        .path("/api/story/**")
                        .uri("lb://match-service"))
                .build();
    }
}