package com.smartrecruit.match;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

// scanBasePackages 必须带上 com.smartrecruit.common，
// 否则 common 里的 GlobalExceptionHandler 不会被扫描到（默认只扫本服务的包），
// 异常会绕过统一封装、直接返回带堆栈的 500。
//
// T67 §C：打开定时任务 —— 站内通知的"系统主动生成"那一半靠它
// （com.smartrecruit.match.task.NotificationScanTask，每 6 小时一轮、启动后 30 秒先跑一次）。
// @EnableScheduling 是 Spring 自带能力，没有引入任何新依赖。
@SpringBootApplication(scanBasePackages = {"com.smartrecruit.match", "com.smartrecruit.common"})
@EnableDiscoveryClient
@EnableFeignClients
@EnableScheduling
public class MatchApplication {

    public static void main(String[] args) {
        SpringApplication.run(MatchApplication.class, args);
    }
}
