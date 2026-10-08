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
                // T67 §B/§C：面试题库与站内通知同样落在 match-service。
                // 为什么还是 match-service：题库与通知都**贴着他的数据域**——
                // 通知的来源是 application（投递流水线）的"超期未更新"，
                // 题库与 interview_story（经历素材库）同属"面试准备"这一个面；
                // 再拆一个服务只会多一个 Nacos 实例与一轮 Feign，换不来任何解耦收益。
                .route("match-question", r -> r
                        .path("/api/question/**")
                        .uri("lb://match-service"))
                .route("match-notification", r -> r
                        .path("/api/notification/**")
                        .uri("lb://match-service"))
                .build();
    }
}