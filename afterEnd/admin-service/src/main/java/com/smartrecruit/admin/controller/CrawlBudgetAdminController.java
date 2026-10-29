package com.smartrecruit.admin.controller;

import com.smartrecruit.admin.client.JobFeignClient;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.utils.JwtUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * T147：今日采集额度（只读，给管理端页面显示"还能采多少"）。
 *
 * <h3>为什么这里要单独包一层</h3>
 * 额度账本在 job-service（{@code GET /api/job/admin/crawl-budget}），
 * 而前端只跟 admin-service 说话。包一层的好处是前端不必知道"这个功能属于哪个服务"，
 * 也不需要为了一个只读接口多配一条网关路由。
 *
 * <p>token 显式透传：本接口在请求线程里被调用，Feign 的自动透传本来也能work，
 * 但把身份写进方法签名能让"这次查询是替谁查的"一目了然 ——
 * 额度是<b>按 user 记账</b>的，查错人的账会得到一句"今天还剩很多"的假结论。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class CrawlBudgetAdminController {

    private final JobFeignClient jobFeignClient;

    @GetMapping("/crawl-budget")
    public Result<Map<String, Object>> budget(
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Result<Map<String, Object>> result = jobFeignClient.crawlBudget(authorization);
        if (result == null) {
            return Result.error("额度服务无响应");
        }
        return result;
    }
}
