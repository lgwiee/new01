package com.smartrecruit.job.ingest;

import com.smartrecruit.job.dto.BossJobItem;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * T148-P1②：bridge 回传结果当<b>不可信输入</b>校验。
 *
 * <h3>它守的是什么</h3>
 * 回传数据经过用户浏览器（bridge → 扩展 → 页面），<b>不是我们进程内产生的</b>；
 * 现在这些字段直接入库，任何一处被篡改/错位都会污染 {@code job} 表。本服务把它们当
 * 不可信输入逐字段定界：非法字段<b>丢这一条</b>（不丢整批），清洗字段（去控制字符/截断/
 * 薪资超界不写脏值）<b>保留该条</b>。
 *
 * <h3>设计要点</h3>
 * <ol>
 *   <li><b>丢单条 vs 清洗</b>：{@code source_job_id} / {@code source_url} / {@code title} 缺失、
 *       以及 ID 非法 / URL 不在白名单 / JD 超 200KB，是"这一条根本不能要" → 丢单条；
 *       {@code title/company/city} 过长与 {@code salary} 解析越界是"能救" → 清洗后保留。</li>
 *   <li><b>不改正常入库行为</b>：所有阈值以 2026-10-29 全表画像为默认值（见
 *       {@link IngestGuardProperties} 注释），50 条历史样本跑校验必须 {@code accepted=50/rejected=0}。</li>
 *   <li><b>不因一条脏数据让整批失败</b>：校验是只读判定 + 列表过滤，单条异常只在它自己这一行
 *       被移除，剩余条目照常走 {@code JobIngestServiceImpl} 的入库循环（那里面每条失败只计
 *       {@code failed}、不回滚整批，是 T148 之前就有的行为）。</li>
 * </ol>
 *
 * <h3>统计数据留痕</h3>
 * 每批产出 {@link IngestGuardResult}：{@code received / accepted / rejected} +
 * 拒绝原因分桶 + 截断样本，由调用方在 {@code rejected>0} 时打 WARN。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IngestGuard {

    /** 拒绝原因（也用作结果分桶的 key）。命名刻意让人一眼看出"这条为什么没要"。 */
    public enum RejectReason {
        MISSING_TITLE,
        MISSING_SOURCE_JOB_ID,
        BAD_SOURCE_JOB_ID,
        MISSING_SOURCE_URL,
        BAD_SOURCE_URL_SCHEME,
        BAD_SOURCE_URL_HOST,
        JD_TOO_LONG
    }

    private final IngestGuardProperties props;

    /** 控制字符（C0 + DEL），title/company/city 里不该出现，统一剥掉。 */
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x1F\\x7F]");

    /**
     * 对一批回传结果做校验 + 清洗，返回过滤后的"可入库"列表与统计。
     *
     * <p>{@code enabled=false} 时整批原样放行（退回 T148 之前行为），仅记录 {@code received=accepted}。
     *
     * @param items 采集端 / 手工粘贴解析出的原始职位列表（<b>会被原地清洗</b>：去控制字符、截断、薪资超界置空）
     * @return 统计结果；{@link IngestGuardResult#getAccepted()} 是调用方应继续入库的那批
     */
    public IngestGuardResult filter(List<BossJobItem> items) {
        IngestGuardResult result = new IngestGuardResult();
        result.setReceived(items == null ? 0 : items.size());

        if (items == null || items.isEmpty()) {
            return result;
        }

        if (!props.isEnabled()) {
            // 整批原样放行（退回 T148 之前行为）：received=accepted，且 acceptedItems 必须回填，
            // 否则调用方拿到空列表会整批不入库。
            result.setAccepted(items.size());
            result.getAcceptedItems().addAll(items);
            return result;
        }

        List<BossJobItem> accepted = new ArrayList<>(items.size());
        for (BossJobItem item : items) {
            RejectReason reason = validate(item);
            if (reason != null) {
                result.markRejected(reason, rejectSample(item));
                continue;
            }
            normalize(item);
            accepted.add(item);
            result.getAcceptedItems().add(item);
            result.markAccepted();
        }
        result.setReceived(items.size());
        return result;
    }

    /**
     * 判定单条是否合法；返回 {@code null} = 通过，返回原因 = 该条应被丢弃。
     *
     * <p>校验顺序：先必填缺失（title / source_job_id），再字段形态（ID 白名单、URL scheme+host、
     * JD 长度）。薪资不在这里拒绝——超界只置空、保留该条。
     */
    RejectReason validate(BossJobItem item) {
        if (item == null) {
            return RejectReason.MISSING_SOURCE_URL; // 极端情况，归到"缺 URL"桶
        }

        if (props.isRejectOnMissingTitle()
                && (item.getTitle() == null || item.getTitle().isBlank())) {
            return RejectReason.MISSING_TITLE;
        }
        if (props.isRejectOnMissingSourceJobId()
                && (item.getJobId() == null || item.getJobId().isBlank())) {
            return RejectReason.MISSING_SOURCE_JOB_ID;
        }
        if (item.getJobId() != null && !item.getJobId().isBlank()) {
            String id = item.getJobId();
            if (id.length() < props.getSourceJobIdMinLen()
                    || id.length() > props.getSourceJobIdMaxLen()
                    || !id.matches(props.getSourceJobIdRegex() + "+")) {
                return RejectReason.BAD_SOURCE_JOB_ID;
            }
        }

        if (item.getSourceUrl() == null || item.getSourceUrl().isBlank()) {
            return RejectReason.MISSING_SOURCE_URL;
        }
        UrlCheck urlCheck = checkUrl(item.getSourceUrl());
        if (!urlCheck.schemeOk) {
            return RejectReason.BAD_SOURCE_URL_SCHEME;
        }
        if (!urlCheck.hostOk) {
            return RejectReason.BAD_SOURCE_URL_HOST;
        }

        // jd_text 长度上界（仅 description 这一主载体；resolveJdText 优先取它）。
        // 下界（≥80 才算"有 JD"）不在此处拒绝——低于下界只是"无 JD"，由现有口径处理。
        String desc = item.getDescription();
        if (desc != null && desc.length() > props.getJdMaxChars()) {
            return RejectReason.JD_TOO_LONG;
        }

        return null;
    }

    /**
     * 对通过校验的条目做<b>原地清洗</b>：title/company/city 去控制字符 + 截断；
     * salary 解析越界则置空（不写脏值），保留该条。
     */
    void normalize(BossJobItem item) {
        item.setTitle(truncate(stripControl(item.getTitle()), props.getTitleMaxChars()));
        item.setCompany(truncate(stripControl(item.getCompany()), props.getCompanyMaxChars()));
        item.setCity(truncate(stripControl(item.getCity()), props.getCityMaxChars()));

        // salary：解析失败或越界 → 置空（不写脏值），但保留这一条。
        if (item.getSalary() != null && !item.getSalary().isBlank()) {
            boolean ok = isSalaryInRange(item.getSalary());
            if (!ok) {
                item.setSalary(null);
            }
        }
    }

    private static String stripControl(String value) {
        if (value == null) {
            return null;
        }
        return CONTROL_CHARS.matcher(value).replaceAll("");
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    /**
     * 校验 URL：协议必须是 http/https，host 必须在白名单（按后缀，覆盖子域）。
     *
     * <p>用 {@link java.net.URI#getHost()} 取 host，比自己切字符串更鲁棒
     * （能正确处理端口、IPv6、大小写、punycode 等）；解析失败的 URL 一律判 host 非法。
     */
    UrlCheck checkUrl(String url) {
        UrlCheck check = new UrlCheck();
        if (props.isRequireHttpScheme()
                && !url.startsWith("http://") && !url.startsWith("https://")) {
            check.schemeOk = false;
            return check;
        }
        try {
            java.net.URI uri = java.net.URI.create(url);
            String host = uri.getHost();
            if (host == null) {
                check.schemeOk = true; // 协议看着对，但取不到 host
                check.hostOk = false;
                return check;
            }
            host = host.toLowerCase();
            check.schemeOk = true;
            for (String allowed : props.getAllowedHosts()) {
                if (host.equals(allowed) || host.endsWith("." + allowed)) {
                    check.hostOk = true;
                    break;
                }
            }
        } catch (IllegalArgumentException e) {
            // URI.create 抛异常 = URL 本身不合法（含控制字符、非法转义等）
            check.schemeOk = false;
            check.hostOk = false;
        }
        return check;
    }

    private static class UrlCheck {
        boolean schemeOk = true;
        boolean hostOk = false;
    }

    /**
     * 薪资解析：把 "15-30K" / "15-30K·18薪" / "150-200元/天" / "1.5-3万/月" / "面议" 等
     * 统一换算成"月收入（K）"区间，判断是否在 [{@code salaryMinK}, {@code salaryMaxK}] 内。
     *
     * <p><b>越界或解析失败一律返回 false</b>（调用方据此事把 salary 置空、不写脏值），
     * 但<b>不拒绝整条</b>——薪资是可选字段，"算不出来"不该丢掉一条好岗位。
     *
     * <p>单位换算：{@code 万}→×10（1万/月=10K/月）；{@code 元}→÷1000；{@code k/K} 或无单位→×1。
     */
    boolean isSalaryInRange(String salary) {
        if (salary == null || salary.isBlank()) {
            return true; // 空薪资不算"脏值"，调用方保持原样（这条不进 jd/salary 写入逻辑）
        }
        String s = salary.toLowerCase().replaceAll("[·.]\\s*\\d+\\s*薪", ""); // 去 "·18薪" 装饰
        double factor;
        if (s.contains("万")) {
            factor = 10.0;
        } else if (s.contains("元")) {
            factor = 1.0 / 1000.0;
        } else {
            factor = 1.0; // k/K 或裸数字都按 K 计
        }
        double[] range = parseRange(s);
        if (range == null) {
            return false; // 解析不出数字（如"面议"）= 无法确认合法 → 视为脏值置空
        }
        double minK = range[0] * factor;
        double maxK = range[1] * factor;
        return minK >= props.getSalaryMinK() && maxK <= props.getSalaryMaxK();
    }

    /** 抽出 min/max（K 前的数值）；单值时 min=max。抽不出返回 null。 */
    private double[] parseRange(String s) {
        java.util.regex.Matcher m = Pattern
                .compile("(\\d+(?:\\.\\d+)?)\\s*[-~到至]\\s*(\\d+(?:\\.\\d+)?)")
                .matcher(s);
        if (m.find()) {
            return new double[]{Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2))};
        }
        java.util.regex.Matcher single = Pattern.compile("(\\d+(?:\\.\\d+)?)").matcher(s);
        if (single.find()) {
            double v = Double.parseDouble(single.group(1));
            return new double[]{v, v};
        }
        return null;
    }

    private static String rejectSample(BossJobItem item) {
        StringBuilder sb = new StringBuilder();
        if (item.getTitle() != null) {
            sb.append("title=").append(item.getTitle()).append("; ");
        }
        if (item.getSourceUrl() != null) {
            sb.append("url=").append(item.getSourceUrl());
        }
        return sb.toString();
    }
}
