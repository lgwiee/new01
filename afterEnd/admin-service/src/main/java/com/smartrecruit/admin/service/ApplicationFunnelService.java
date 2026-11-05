package com.smartrecruit.admin.service;

import com.smartrecruit.admin.dto.ApplicationFunnelResponse;
import com.smartrecruit.admin.dto.DailyTrendRow;
import com.smartrecruit.admin.dto.FunnelTrendResponse;
import com.smartrecruit.admin.dto.SourceStatRow;
import com.smartrecruit.admin.dto.StatusStatRow;
import com.smartrecruit.admin.dto.WeeklyDigestResponse;
import com.smartrecruit.admin.mapper.ApplicationStatMapper;
import com.smartrecruit.common.enums.ApplicationSource;
import com.smartrecruit.common.enums.ApplicationStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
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
 * <p><b>口径限制（毕业设计里要写清楚，别当成缺陷藏起来）：</b>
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

    // ============================ T60 / E4：时间维度 ============================

    /** 趋势默认窗口天数。 */
    private static final int DEFAULT_TREND_DAYS = 7;

    /** 趋势窗口上下限：拿 90 天以上没有意义（库里才 10 条），还会拖慢查询。 */
    private static final int MIN_TREND_DAYS = 1;
    private static final int MAX_TREND_DAYS = 90;

    private static final String GRANULARITY_DAY = "day";
    private static final String GRANULARITY_WEEK = "week";

    /**
     * 按天 / 按周的趋势序列（T60 / E4）。
     *
     * <p><b>为什么按周的数据是按天数据归并出来的，而不是再写一条按周的 SQL：</b>
     * 两条 SQL 就会有两个"周一到底是哪个周一"的实现，一旦分叉，
     * 同一天的数在按天视图和按周视图里会对不上。归并则保证
     * <b>按周的每个点 = 它覆盖的那些天之和</b>，这个等式在代码上不可能不成立。
     *
     * @param days        窗口天数（含今天）；为空用 7，越界压到上下限并在 {@code paramNote} 里说明
     * @param granularity {@code day} / {@code week}；为空或非法值按 {@code day}
     */
    public FunnelTrendResponse trend(Integer days, String granularity) {
        int window = days == null ? DEFAULT_TREND_DAYS : days;
        StringBuilder note = new StringBuilder();

        if (window < MIN_TREND_DAYS) {
            window = MIN_TREND_DAYS;
            note.append("days 小于下限，已按下限 ").append(MIN_TREND_DAYS).append(" 处理。");
        } else if (window > MAX_TREND_DAYS) {
            window = MAX_TREND_DAYS;
            note.append("days 超过上限，已按上限 ").append(MAX_TREND_DAYS).append(" 处理。");
        }

        String gran = GRANULARITY_WEEK.equalsIgnoreCase(granularity)
                ? GRANULARITY_WEEK
                : GRANULARITY_DAY;
        if (granularity != null && !granularity.isBlank() && !gran.equals(granularity)) {
            note.append("granularity 只支持 day / week，收到「").append(granularity)
                    .append("」，已按 day 处理。");
        }

        LocalDate today = LocalDate.now();
        LocalDate from = today.minusDays(window - 1);
        // 按周时把起点顶到周一，否则第一周会是"残周"，和后面几周不可比。
        if (GRANULARITY_WEEK.equals(gran)) {
            from = from.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        }
        LocalDate toExclusive = today.plusDays(1);

        List<DailyTrendRow> createdRows = nullToEmpty(
                applicationStatMapper.dailyCreatedBetween(from.toString(), toExclusive.toString()));
        List<DailyTrendRow> changedRows = nullToEmpty(
                applicationStatMapper.dailyStatusChangedBetween(
                        from.toString(), toExclusive.toString(),
                        codesMatching(ApplicationStatus::isInterviewReached),
                        codesMatching(s -> s == ApplicationStatus.REJECTED)));

        Map<String, DailyTrendRow> createdByDay = byDay(createdRows);
        Map<String, DailyTrendRow> changedByDay = byDay(changedRows);

        FunnelTrendResponse response = new FunnelTrendResponse();
        response.setGeneratedAt(LocalDateTime.now());
        response.setTimezone(ZoneId.systemDefault().toString());
        response.setGranularity(gran);
        response.setFrom(from);
        response.setToExclusive(toExclusive);

        int bucketSize = GRANULARITY_WEEK.equals(gran) ? 7 : 1;
        int totalNew = 0;
        int totalChanged = 0;
        int totalPassed = 0;
        int totalRejected = 0;

        for (LocalDate bucketStart = from; !bucketStart.isAfter(today);
             bucketStart = bucketStart.plusDays(bucketSize)) {

            LocalDate bucketEnd = bucketStart.plusDays(bucketSize);
            int newApps = 0;
            int changed = 0;
            int passed = 0;
            int rejected = 0;

            for (LocalDate day = bucketStart; day.isBefore(bucketEnd); day = day.plusDays(1)) {
                String key = day.toString();
                DailyTrendRow c = createdByDay.get(key);
                if (c != null) {
                    newApps += safe(c.getCnt());
                }
                DailyTrendRow s = changedByDay.get(key);
                if (s != null) {
                    changed += safe(s.getCnt());
                    passed += safe(s.getPassedCnt());
                    rejected += safe(s.getRejectedCnt());
                }
            }

            FunnelTrendResponse.TrendPoint point = new FunnelTrendResponse.TrendPoint();
            point.setBucketStart(bucketStart);
            point.setLabel(GRANULARITY_WEEK.equals(gran)
                    ? bucketStart + " ~ " + bucketStart.plusDays(6)
                    : bucketStart.toString());
            point.setNewApplications(newApps);
            point.setStatusChanged(changed);
            point.setInterviewReached(passed);
            point.setRejected(rejected);
            response.getPoints().add(point);

            totalNew += newApps;
            totalChanged += changed;
            totalPassed += passed;
            totalRejected += rejected;
        }

        response.setTotalNew(totalNew);
        response.setTotalStatusChanged(totalChanged);
        response.setTotalInterviewReached(totalPassed);
        response.setTotalRejected(totalRejected);
        response.setParamNote(note.toString());
        response.setDefinition("新增投递按 created_at 归属到当天；状态变化 / 进面试 / 被拒按 "
                + "status_changed_at 归属。进面试 = 当前状态为「面试中」或「已offer」，"
                + "「已查看」不算通过。区间一律含起不含止。");

        log.info("漏斗趋势：granularity={} 窗口={}~{} 点位数={} 新增合计={}",
                gran, from, toExclusive, response.getPoints().size(), totalNew);
        return response;
    }

    /**
     * 本周 vs 上周的周报（T60 / E4）。
     *
     * <p>周的定义、时区、各项分子的口径都写进了响应体（{@code weekDefinition} 等字段），
     * 不靠文档解释 —— 接口自己就说得清"这几个数是怎么来的"。
     */
    public WeeklyDigestResponse weeklyDigest() {
        LocalDate today = LocalDate.now();
        LocalDate thisMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate nextMonday = thisMonday.plusDays(7);
        LocalDate lastMonday = thisMonday.minusDays(7);

        WeeklyDigestResponse response = new WeeklyDigestResponse();
        response.setGeneratedAt(LocalDateTime.now());
        response.setTimezone(ZoneId.systemDefault().toString());
        response.setThisWeekStart(thisMonday);
        response.setThisWeekEndExclusive(nextMonday);
        response.setLastWeekStart(lastMonday);
        response.setLastWeekEndExclusive(thisMonday);

        Map<String, Integer> thisByStatus = statusCountsBetween(thisMonday, nextMonday);
        Map<String, Integer> lastByStatus = statusCountsBetween(lastMonday, thisMonday);

        response.setThisWeek(bucket(thisMonday, nextMonday, thisByStatus));
        response.setLastWeek(bucket(lastMonday, thisMonday, lastByStatus));

        WeeklyDigestResponse.Delta delta = new WeeklyDigestResponse.Delta();
        delta.setNewApplications(response.getThisWeek().getNewApplications()
                - response.getLastWeek().getNewApplications());
        delta.setStatusChanged(response.getThisWeek().getStatusChanged()
                - response.getLastWeek().getStatusChanged());
        delta.setInterviewReached(response.getThisWeek().getInterviewReached()
                - response.getLastWeek().getInterviewReached());
        delta.setOffer(response.getThisWeek().getOffer() - response.getLastWeek().getOffer());
        delta.setRejected(response.getThisWeek().getRejected() - response.getLastWeek().getRejected());
        delta.setPassRate(response.getThisWeek().getPassRate()
                .subtract(response.getLastWeek().getPassRate()));
        response.setDelta(delta);

        for (ApplicationStatus status : ApplicationStatus.ordered()) {
            int tw = thisByStatus.getOrDefault(status.getCode(), 0);
            int lw = lastByStatus.getOrDefault(status.getCode(), 0);
            WeeklyDigestResponse.StatusCompare row = new WeeklyDigestResponse.StatusCompare();
            row.setStatus(status.getCode());
            row.setLabel(status.getLabel());
            row.setThisWeek(tw);
            row.setLastWeek(lw);
            row.setDelta(tw - lw);
            response.getStatusBreakdown().add(row);
        }

        response.setWeekDefinition("本周 = 本周一 00:00（含）～ 下周一 00:00（不含），"
                + "一周以周一为起点（ISO 口径）；上周 = 上周一 ～ 本周一。时区为服务端本地时区。");
        response.setNewApplicationDefinition("新增投递 = created_at 落在本周区间内的投递条数。");
        response.setInterviewReachedDefinition("进入面试 = 当前状态为「面试中」或「已offer」，"
                + "且 status_changed_at 落在本周区间内；「已查看」不算通过。");
        response.setConversionDefinition("转化率 = 进入面试数 ÷ 本周发生状态变化的条数。"
                + "分母不用新增投递数：上周创建、本周才推进的投递也应计入分母。");
        response.setAttributionNote("库里只存当前状态与最后一次变更时刻，没有状态变更流水表。"
                + "因此本报表说的是「最后一次状态变化发生在这一周」的口径，"
                + "不是「这一周发生过什么」的完整历史；同一周内改过两次状态的投递只记为最后一次。");

        log.info("周报：本周 新增={} 进面试={}；上周 新增={} 进面试={}",
                response.getThisWeek().getNewApplications(), response.getThisWeek().getInterviewReached(),
                response.getLastWeek().getNewApplications(), response.getLastWeek().getInterviewReached());
        return response;
    }

    /** 区间内按当前状态分组的计数（状态码 -> 条数，只保留 7 个合法状态）。 */
    private Map<String, Integer> statusCountsBetween(LocalDate from, LocalDate toExclusive) {
        Map<String, Integer> map = new LinkedHashMap<>();
        List<StatusStatRow> rows = applicationStatMapper.statByStatusBetween(
                from.toString(), toExclusive.toString());
        if (rows == null) {
            return map;
        }
        for (StatusStatRow row : rows) {
            if (row.getStatus() == null || !ApplicationStatus.isValid(row.getStatus())) {
                // 与漏斗同一处理：非法值不并进任何一档，否则数字和 GROUP BY 对不上。
                continue;
            }
            map.put(row.getStatus(), safe(row.getCnt()));
        }
        return map;
    }

    /** 用一份"各状态计数"装出一周的汇总桶。 */
    private WeeklyDigestResponse.WeekBucket bucket(LocalDate from, LocalDate toExclusive,
                                                   Map<String, Integer> byStatus) {
        WeeklyDigestResponse.WeekBucket bucket = new WeeklyDigestResponse.WeekBucket();
        bucket.setLabel(from + " ~ " + toExclusive.minusDays(1));
        bucket.setNewApplications(applicationStatMapper.countCreatedBetween(
                from.toString(), toExclusive.toString()));

        int changed = 0;
        for (Integer count : byStatus.values()) {
            changed += count == null ? 0 : count;
        }
        int interviewReached = 0;
        for (ApplicationStatus status : ApplicationStatus.ordered()) {
            if (status.isInterviewReached()) {
                interviewReached += byStatus.getOrDefault(status.getCode(), 0);
            }
        }
        bucket.setStatusChanged(changed);
        bucket.setInterviewReached(interviewReached);
        bucket.setOffer(byStatus.getOrDefault(ApplicationStatus.OFFER.getCode(), 0));
        bucket.setRejected(byStatus.getOrDefault(ApplicationStatus.REJECTED.getCode(), 0));
        bucket.setPassRate(percentage(interviewReached, changed));
        return bucket;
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

    /** 把按天聚合的结果按 {@code yyyy-MM-dd} 索引，便于按日期对齐两条 SQL。 */
    private static Map<String, DailyTrendRow> byDay(List<DailyTrendRow> rows) {
        Map<String, DailyTrendRow> map = new LinkedHashMap<>();
        for (DailyTrendRow row : rows) {
            if (row == null || row.getDay() == null) {
                continue;
            }
            map.put(row.getDay(), row);
        }
        return map;
    }

    private static <T> List<T> nullToEmpty(List<T> rows) {
        return rows == null ? Collections.emptyList() : rows;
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
