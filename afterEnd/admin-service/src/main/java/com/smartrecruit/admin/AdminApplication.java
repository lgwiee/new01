package com.smartrecruit.admin;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 管理服务。
 *
 * <p>职责：
 * <ul>
 *   <li>管理端大盘的数据聚合（跨 job / resume / user 三个服务）</li>
 *   <li>采集任务的编排与调度（可启动、可中断）</li>
 *   <li>用户、岗位的管理动作转发</li>
 * </ul>
 */
// scanBasePackages 必须带上 com.smartrecruit.common，
// 否则 common 里的 GlobalExceptionHandler 不会被扫描到（默认只扫本服务的包），
// 异常会绕过统一封装、直接返回带堆栈的 500。
@SpringBootApplication(scanBasePackages = {"com.smartrecruit.admin", "com.smartrecruit.common"})
@EnableDiscoveryClient
@EnableFeignClients
@EnableScheduling
public class AdminApplication {

    public static void main(String[] args) {
        SpringApplication.run(AdminApplication.class, args);
    }
}
