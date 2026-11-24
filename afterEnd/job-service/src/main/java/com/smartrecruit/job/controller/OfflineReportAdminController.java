package com.smartrecruit.job.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.smartrecruit.common.audit.annotation.AuditAction;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.job.dto.OfflineReportReviewRequest;
import com.smartrecruit.job.dto.OfflineReportRow;
import com.smartrecruit.job.dto.OfflineReportStatsResponse;
import com.smartrecruit.job.exception.OfflineReportException;
import com.smartrecruit.job.service.JobOfflineReportService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 管理端「标注核实」队列（T107）。
 *
 * <p><b>为什么挂在 job-service 而不是 admin-service</b>：
 * 队列的每一次操作都会改 {@code job_offline_report}、{@code user_report_stat}、
 * {@code notification} 和 {@code job} 这四张表，而"确认下架"要调
 * {@code JobService#updateStatus} —— 它就在本服务里。放到 admin-service 就得反过来
 * Feign 调本服务的三个端点，多一层网络调用、多一个失败点，还多一份口径要同步。
 *
 * <p>鉴权：路径在 {@code /api/job/admin/**} 下，但 <b>job-service 的
 * {@code SecurityConfig} 是逐条声明的</b>（不像 admin-service 那样整段
 * {@code /api/admin/**} 一刀切），所以本文件的三个前缀已在那边登记为 admin-only；
 * 漏登记的话这里就是一处匿名可写的暴露面。
 *
 * <p>前端实际调用走网关的 {@code /api/job/admin/offline-report/**}
 * （管理端 {@code JobManage.vue} 同一套直连方式，见 {@code api/admin.js}）。
 */
@Slf4j
@RestController
@RequestMapping("/api/job/admin/offline-report")
@RequiredArgsConstructor
public class OfflineReportAdminController {

    private final JobOfflineReportService reportService;

    /**
     * 队列列表。
     *
     * <p>默认排序由 SQL 决定（被标注次数 desc、最早标注时间 asc），前端不传排序参数 ——
     * 让"哪个该先处理"只有一个定义处，免得前端某个下拉一改就和运营口径分叉。
     */
    @GetMapping("/list")
    public Result<IPage<OfflineReportRow>> list(
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") Integer page,
            @RequestParam(defaultValue = "10") Integer size) {
        return Result.success(reportService.page(status, source, from, to, keyword,
                page == null ? 1 : page, size == null ? 10 : size));
    }

    /** 顶部统计：待核实 N / 今日新增 N / 今日恶意 N。 */
    @GetMapping("/stats")
    public Result<OfflineReportStatsResponse> stats() {
        return Result.success(reportService.stats());
    }

    @GetMapping("/{id}")
    public Result<OfflineReportRow> detail(@PathVariable Long id) {
        OfflineReportRow row = reportService.detail(id);
        if (row == null) {
            return Result.error(ResultCode.NOT_FOUND.getCode(), "标注记录不存在");
        }
        return Result.success(row);
    }

    /**
     * 确认下架。
     *
     * <p>body 可省略；{@code {"note":"…"}} 会写进 {@code review_note}，
     * 默认写 {@code user_report}（与 {@code job.offline_reason} 同值，便于对账）。
     */
    @AuditAction(action = "JOB_CONFIRM_OFFLINE", level = "D", target = "REPORT", targetIdParam = "id")
    @PostMapping("/{id}/confirm-offline")
    public Result<OfflineReportRow> confirmOffline(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, String> body,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long adminId = TokenAuth.userId(authorization);
        try {
            return Result.success(reportService.confirmOffline(id, adminId, body == null ? null : body.get("note")));
        } catch (OfflineReportException e) {
            return Result.error(e.getCode(), e.getCodeName() + ": " + e.getMessage());
        }
    }

    /**
     * 驳回（不下架）。{@code malicious=true} 会进入恶意计数 —— 可能触发通知与封禁。
     */
    @AuditAction(action = "JOB_REPORT_REJECT", level = "D", target = "REPORT", targetIdParam = "id")
    @PostMapping("/{id}/reject")
    public Result<OfflineReportRow> reject(
            @PathVariable Long id,
            @RequestBody(required = false) OfflineReportReviewRequest body,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long adminId = TokenAuth.userId(authorization);
        boolean malicious = body != null && Boolean.TRUE.equals(body.getMalicious());
        try {
            return Result.success(reportService.reject(id, adminId, malicious, body == null ? null : body.getNote()));
        } catch (OfflineReportException e) {
            return Result.error(e.getCode(), e.getCodeName() + ": " + e.getMessage());
        }
    }

    /** 忽略重复：不改岗位状态。 */
    @PostMapping("/{id}/ignore")
    public Result<OfflineReportRow> ignore(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, String> body,
            @RequestHeader(value = JwtUtils.HEADER_NAME, required = false) String authorization) {
        Long adminId = TokenAuth.userId(authorization);
        try {
            return Result.success(reportService.ignore(id, adminId, body == null ? null : body.get("note")));
        } catch (OfflineReportException e) {
            return Result.error(e.getCode(), e.getCodeName() + ": " + e.getMessage());
        }
    }

    /**
     * 解除某个用户的标注封禁（工单：申诉不做，但 {@code banned_until} 要能手工清掉）。
     *
     * <p>返回体里带 userId 与清掉后的状态，方便管理端就地提示"已解除"而不是只弹一句 Success。
     */
    @PostMapping("/unban")
    public Result<Map<String, Object>> unban(@RequestParam Long userId,
                                             @RequestHeader(value = JwtUtils.HEADER_NAME, required = false)
                                             String authorization) {
        Long adminId = TokenAuth.userId(authorization);
        try {
            reportService.unban(userId);
        } catch (OfflineReportException e) {
            return Result.error(e.getCode(), e.getCodeName() + ": " + e.getMessage());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("userId", userId);
        data.put("bannedUntil", null);
        data.put("operatedBy", adminId);
        log.info("[T107] 管理员 {} 解除了用户 {} 的标注限制", adminId, userId);
        return Result.success(data);
    }
}
