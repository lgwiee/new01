package com.smartrecruit.admin.controller;

import com.smartrecruit.admin.dto.ApplicationFunnelResponse;
import com.smartrecruit.admin.service.ApplicationFunnelService;
import com.smartrecruit.common.result.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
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
}
