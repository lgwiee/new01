package com.smartrecruit.job;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * 注意 scanBasePackages 必须显式带上 com.smartrecruit.common。
 *
 * <p>默认扫描范围只是启动类所在的包（com.smartrecruit.job），
 * 而 GlobalExceptionHandler 在 com.smartrecruit.common.exception ——
 * 不加这一行它就是个摆设：所有异常都会走到 Spring 默认的 /error，
 * 返回带堆栈的 500，前端的 res.message 永远拿不到可读信息。
 */
@SpringBootApplication(scanBasePackages = {"com.smartrecruit.job", "com.smartrecruit.common"})
@EnableDiscoveryClient
@EnableFeignClients
public class JobApplication {

    public static void main(String[] args) {
        SpringApplication.run(JobApplication.class, args);
    }

}