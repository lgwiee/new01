package com.smartrecruit.admin.controller;

import com.smartrecruit.common.collect.CollectErrorCodes;
import com.smartrecruit.common.result.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * T147 任务1：采集错误码字典（一次拉全表）。
 *
 * <h3>为什么给前端一个"拉全表"的接口，而不是在每条任务上塞结构化字段</h3>
 * 采集任务的错误是一个 {@code error_message} 字符串（{@code crawl_task} 里就一列），
 * 码藏在文字里（"详情接口返回 HTTP 502：…"、"风控码 36"）。
 * 要在每条上塞结构，就得改 {@code crawl_task} 的表结构、改入参、改历史数据，
 * 而且以后新增一种错误还得再改一次。
 *
 * <p>字典是<b>几十条、几乎不变</b>的数据：前端拉一次、缓存住，按码本地翻译即可。
 * 后端只保证"码 → 人话"这一份映射是唯一的（在 common 的 {@link CollectErrorCodes}）。
 *
 * <h3>为什么在 admin-service 而不是 job-service</h3>
 * 前端只跟 admin-service 说话（{@code /api/admin/**} 已经整段过了管理员过滤）。
 * 让前端为了一张静态字典再去调 job-service，等于多开一条跨服务链路，
 * 而这条链路的唯一作用是把一份常量搬过来。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin")
public class CollectErrorDictController {

    /**
     * 全量字典：{@code {"37": {code,title,explanation,suggestedAction,retryable,unknown}, ...}}。
     *
     * <p>响应体只有几十条、无 PII、无动态数据，可以直接给前端缓存。
     */
    @GetMapping("/collect-errors")
    public Result<Map<String, CollectErrorCodes.Entry>> dict() {
        return Result.success(CollectErrorCodes.all());
    }
}
