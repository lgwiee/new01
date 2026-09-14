package com.smartrecruit.admin.service;

import com.smartrecruit.admin.dto.ApplicationFunnelResponse;
import com.smartrecruit.admin.dto.SourceStatRow;
import com.smartrecruit.admin.dto.StatusStatRow;
import com.smartrecruit.admin.mapper.ApplicationStatMapper;
import com.smartrecruit.common.enums.ApplicationSource;
import com.smartrecruit.common.enums.ApplicationStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 投递漏斗分析（T16/P3）。
 *
 * <p>本类的全部职责就是把两条 SQL 的结果翻译成前端能直接画的形状：
 * <ul>
 *   <li>{@code GROUP BY status} → 7 档漏斗（缺档补 0）+ 原始计数对照表；</li>
 *   <li>{@code GROUP BY source} → 各来源通过率。</li>
 * </ul>
 *
 * <p><b>为什么把原始计数也回给前端：</b>验收要求"漏斗数字与数据库 {@code GROUP BY status}
 * 完全一致"。让人自己去跑 SQL 比对是一回事，把两者放进同一个响应里、
 * 一屏就能看出来是另一回事。{@code rawGroupByStatus} 就是为此存在的。
 *
 * <p><b>口径限制（论文里要写清楚，别当成缺陷藏起来）：</b>
 * 本系统只存投递的<b>当前状态</b>、不存状态变更流水表。所以
 * "各状态的计数"是"此刻停在这个状态的有多少条"，而不是"历史上进入过这个状态的有多少条"；
 * "平均停留时长"是"停在当前状态已经多久"，而不是"每个状态各自待了多久"。
 * 要做后者需要一张 {@code application_status_log}，那超出 P3 的范围。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApplicationFunnelService {

    private final ApplicationStatMapper applicationStatMapper;

    public ApplicationFunnelResponse funnel() {
        ApplicationFunnelResponse response = new ApplicationFunnelResponse();
        response.setGeneratedAt(LocalDateTime.now());

        int total = applicationStatMapper.countAll();
        response.setTotal(total);

        // ---- 1. 一条 GROUP BY status 同时喂给"漏斗计数"和"原始对照表" ----
        List<StatusStatRow> rows = applicationStatMapper.statByStatus();
        if (rows == null) {
            rows = new ArrayList<>();
        }
        Map<String, StatusStatRow> rowByStatus = new LinkedHashMap<>();
        for (StatusStatRow row : rows) {
            if (row.getStatus() == null) {
                continue;
            }
            rowByStatus.put(row.getStatus(), row);
            if (ApplicationStatus.isValid(row.getStatus())) {
                response.getRawGroupByStatus().put(row.getStatus(), safe(row.getCnt()));
            } else {
                // 非法值单独列出：它们不属于 7 档中的任何一档，
                // 悄悄并进某一档会让漏斗数字和 GROUP BY 结果对不上。
                response.getIllegalStatusInDb().put(row.getStatus(), safe(row.getCnt()));
            }
        }

        for (ApplicationStatus status : ApplicationStatus.ordered()) {
            StatusStatRow row = rowByStatus.get(status.getCode());
            int count = row == null ? 0 : safe(row.getCnt());

            ApplicationFunnelResponse.FunnelStage stage = new ApplicationFunnelResponse.FunnelStage();
            stage.setStatus(status.getCode());
            stage.setLabel(status.getLabel());
            stage.setCount(count);
            stage.setPercentage(percentage(count, total));
            stage.setAvgHoursInStatus(row == null || row.getAvgHours() == null
                    ? null
                    : row.getAvgHours().setScale(1, RoundingMode.HALF_UP));
            stage.setInterviewReachedCount(status.isInterviewReached() ? count : 0);
            stage.setTerminal(status.isTerminal());
            stage.setNextStates(status.nextStates().stream()
                    .map(ApplicationStatus::getCode).collect(Collectors.toList()));
            response.getStatusFunnel().add(stage);
        }

        // ---- 2. 各来源通过率 ----
        List<String> passedCodes = codesMatching(ApplicationStatus::isInterviewReached);
        List<String> rejectedCodes = codesMatching(s -> s == ApplicationStatus.REJECTED);
        List<String> progressCodes = codesMatching(ApplicationStatus::isInProgress);

        List<SourceStatRow> sourceRows = applicationStatMapper.statBySource(
                passedCodes, rejectedCodes, progressCodes);
        if (sourceRows != null) {
            for (SourceStatRow row : sourceRows) {
                ApplicationSource source = ApplicationSource.of(row.getSource());
                ApplicationFunnelResponse.SourcePassRate rate = new ApplicationFunnelResponse.SourcePassRate();
                rate.setSource(row.getSource());
                rate.setLabel(source == null ? row.getSource() : source.getLabel());
                int sourceTotal = safe(row.getCnt());
                rate.setTotal(sourceTotal);
                rate.setInterviewReached(safe(row.getPassedCnt()));
                rate.setRejected(safe(row.getRejectedCnt()));
                rate.setInProgress(safe(row.getProgressCnt()));
                rate.setPassRate(percentage(rate.getInterviewReached(), sourceTotal));
                response.getSourcePassRate().add(rate);
            }
        }

        response.setPassDefinition("通过 = 当前状态已进入「面试中」或「已offer」；"
                + "在「待投递/已投递/已查看」的不算通过。");
        response.setDwellDefinition("平均停留时长 = 当前状态下 AVG(TIMESTAMPDIFF(HOUR, status_changed_at, NOW()))，"
                + "单位为小时；只反映「已经停在当前状态多久」，不代表各历史阶段各自的耗时。");

        log.info("漏斗分析：total={} 非法状态值组数={}", total, response.getIllegalStatusInDb().size());
        return response;
    }

    // ============================ 内部工具 ============================

    private static List<String> codesMatching(java.util.function.Predicate<ApplicationStatus> predicate) {
        return ApplicationStatus.ordered().stream()
                .filter(predicate)
                .map(ApplicationStatus::getCode)
                .collect(Collectors.toList());
    }

    private static int safe(Integer value) {
        return value == null ? 0 : value;
    }

    /** 百分比，保留 1 位；分母为 0 时返回 0.0 而不是 null —— 前端不用再判空。 */
    private static BigDecimal percentage(int part, int whole) {
        if (whole <= 0) {
            return BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(part)
                .multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(whole), 1, RoundingMode.HALF_UP);
    }
}
