package com.smartrecruit.admin.controller;

import com.smartrecruit.admin.dto.ApplicationFunnelResponse;
import com.smartrecruit.admin.dto.FunnelTrendResponse;
import com.smartrecruit.admin.dto.WeeklyDigestResponse;
import com.smartrecruit.admin.service.ApplicationFunnelService;
import com.smartrecruit.common.result.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 投递漏斗分析接口（T16/P3）。
 *
 * <p>路径 {@code /api/admin/application-funnel} 在网关里落在 {@code /api/admin/**}
 * 这条路由上 → admin-service，所以它天然是个管理端接口：
 * 看的是**全站**投递数据，而不是某一个用户的流水线。
 * （单个用户的体检在 match-service 的 {@code GET /api/application/health}。）
 *
 * <p>没有加权限注解 —— 本项目现有管理端接口（`/api/admin/**` 全组）都没有鉴权，
 * 这是既有现状。这里保持与之一致，不单独给一个接口加"半套"权限，
 * 免得答辩时被问"为什么只有这个接口要 token、别的不需要"。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class ApplicationFunnelController {

    private final ApplicationFunnelService applicationFunnelService;

    /** 各状态计数 + 各来源通过率 + 平均停留时长。 */
    @GetMapping("/application-funnel")
    public Result<ApplicationFunnelResponse> applicationFunnel() {
        return Result.success(applicationFunnelService.funnel());
    }

    /**
     * 漏斗的时间趋势（T60 / E4）。
     *
     * <p><b>为什么挂在已有的 {@code /api/admin/**} 下、不另开前缀</b>：
     * 网关的 {@code discovery.locator.enabled} 已被 T51 关成 {@code false}，
     * 新前缀必须在 {@code RouteConfig} 里显式加一条路由 —— 那是扩大改动面、
     * 也多一处暴露面。挂在 {@code /api/admin/**} 下则<b>零网关改动</b>，
     * 而且自动继承 {@code AdminOnlyAuthFilter} 对 {@code /api/admin/**} 的保护。
     *
     * @param days        窗口天数（含今天），默认 7，上限 90
     * @param granularity {@code day}（默认）/ {@code week}
     */
    @GetMapping("/application-funnel/trend")
    public Result<FunnelTrendResponse> applicationFunnelTrend(
            @RequestParam(value = "days", required = false) Integer days,
            @RequestParam(value = "granularity", required = false) String granularity) {
        return Result.success(applicationFunnelService.trend(days, granularity));
    }

    /** 本周 vs 上周的周报（T60 / E4）。与趋势同一前缀、同一鉴权口径。 */
    @GetMapping("/application-funnel/weekly-digest")
    public Result<WeeklyDigestResponse> applicationWeeklyDigest() {
        return Result.success(applicationFunnelService.weeklyDigest());
    }
}
