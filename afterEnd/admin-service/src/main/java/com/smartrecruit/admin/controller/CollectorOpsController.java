package com.smartrecruit.admin.controller;

import com.smartrecruit.admin.service.CollectorOpsService;
import com.smartrecruit.admin.task.CollectorWatchdog;
import com.smartrecruit.common.audit.annotation.AuditAction;
import com.smartrecruit.common.result.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 采集端运维端点（T89）：环境检查 / 启动采集端。
 *
 * <p>背景：task 47 因采集端 8000 未启动而失败（Connection refused），
 * 采集台页面上却只显示"失败"，管理员无从知道要先拉起采集端。
 * 这两个端点把「探测 + 拉起」暴露给管理台页面。
 *
 * <p><b>安全</b>：两个端点都挂在 {@code /api/admin/**} 下，
 * 由 {@code SecurityConfig} 注册的 {@code AdminOnlyAuthFilter} 统一拦截
 * （无 token → 401；role≠1 → 403），无需也不应在这里再写一层判定。
 * {@code /start} 只执行服务内写死的白名单脚本，不接受任何外部命令。
 *
 * <p><b>超时提醒</b>：{@code /start} 在采集端需要冷启动时最长阻塞约 60s，
 * 前端调用必须单独放大 axios 超时（全局默认 10s 会把它掐死）。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/collector")
@RequiredArgsConstructor
public class CollectorOpsController {

    private final CollectorOpsService collectorOpsService;
    /** T95 任务3：看门狗，用于把自愈状态挂到 /health 响应里。 */
    private final CollectorWatchdog collectorWatchdog;

    /**
     * 环境检查：探测 {@code http://127.0.0.1:8000/health}。
     * DOWN 是正常答案（200 + up:false），不是接口错误 —— 页面要的是状态。
     *
     * <p>T95 任务3：响应里<b>只新增</b> {@code watchdog} 字段（lastProbeAt / lastStartAt /
     * startCount），原有字段结构完全不变。
     */
    @GetMapping("/health")
    public Result<Map<String, Object>> health() {
        Map<String, Object> h = collectorOpsService.health();
        h.put("watchdog", collectorWatchdog.status());
        return Result.success(h);
    }

    /**
     * 启动采集端：未运行时执行白名单脚本 {@code E:\ds\start-collector.ps1}
     * 并轮询健康检查最多 60s；已在运行则直接返回（幂等）。
     */
    @AuditAction(action = "COLLECTOR_START", level = "D", target = "CRAWL_TASK")
    @PostMapping("/start")
    public Result<Map<String, Object>> start() {
        Map<String, Object> outcome = new LinkedHashMap<>(collectorOpsService.start());
        if (!Boolean.TRUE.equals(outcome.get("up"))) {
            outcome.put("status", "FAILED");
            outcome.putIfAbsent("failReason", outcome.get("note"));
        }
        return Result.success(outcome);
    }

    /**
     * T95 任务3：记录「人工停止」标记。看门狗在标记后 10 分钟内不会自动拉起采集端，
     * 便于维护 / 排错时临时关掉采集端而不被看门狗立刻拉起。
     */
    @AuditAction(action = "COLLECTOR_STOP", level = "D", target = "CRAWL_TASK")
    @PostMapping("/stop")
    public Result<Map<String, Object>> stop() {
        collectorOpsService.markManualStop();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("marked", true);
        data.put("note", "已记录人工停止标记，看门狗 10 分钟内不会自动拉起采集端");
        return Result.success(data);
    }
}
