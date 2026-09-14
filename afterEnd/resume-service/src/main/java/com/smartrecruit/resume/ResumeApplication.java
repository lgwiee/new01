package com.smartrecruit.resume;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableAsync;

// scanBasePackages 必须带上 com.smartrecruit.common，
// 否则 common 里的 GlobalExceptionHandler 不会被扫描到（默认只扫本服务的包），
// 异常会绕过统一封装、直接返回带堆栈的 500。
@SpringBootApplication(scanBasePackages = {"com.smartrecruit.resume", "com.smartrecruit.common"})
@EnableDiscoveryClient
@EnableFeignClients
@EnableAsync
public class ResumeApplication {

    public static void main(String[] args) {
        SpringApplication.run(ResumeApplication.class, args);
    }

}