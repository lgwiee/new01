package com.smartrecruit.job.ingest;

import com.smartrecruit.job.dto.BossJobItem;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * T148-P1②：bridge 回传校验的批次统计结果。
 *
 * <h3>为什么需要一个独立的结果对象</h3>
 * 工单要求"每批记录 {@code received / accepted / rejected}，拒绝原因分桶计数，
 * WARN 日志带样本（截断）"。这一个对象把三件事打包返回给调用方
 * （{@code JobIngestServiceImpl}），由它决定是否打 WARN、怎么打。
 *
 * <h3>样本截断</h3>
 * {@link #samples} 只保留每条拒绝原因的若干截断样本（默认 3 条、每条约 120 字符），
 * 既能在日志里看到"被拒的是长什么样"，又不至于把一整条 200KB 的脏 JD 糊满日志。
 */
public class IngestGuardResult {

    /** 本批送进校验器的条数。 */
    private int received;

    /** 通过校验、保留下来的条数（调用方只对这批做入库）。 */
    private int accepted;

    /** 因字段不合法被丢掉的条数（<b>不丢整批</b>）。 */
    private int rejected;

    /** 拒绝原因分桶计数（如 MISSING_SOURCE_JOB_ID=2、BAD_SOURCE_URL_HOST=1）。 */
    private final Map<IngestGuard.RejectReason, Integer> rejectedByReason = new EnumMap<>(IngestGuard.RejectReason.class);

    /** 截断后的拒绝样本（"原因: 摘要"），最多每原因若干条。 */
    private final List<String> samples = new ArrayList<>();

    /** 通过校验、清洗后的可入库列表（调用方直接拿它继续入库）。 */
    private final List<BossJobItem> acceptedItems = new ArrayList<>();

    /** 样本上限：每原因保留几条。 */
    private static final int MAX_SAMPLES_PER_REASON = 3;

    private final Map<IngestGuard.RejectReason, Integer> sampleCount = new EnumMap<>(IngestGuard.RejectReason.class);

    public void markAccepted() {
        this.accepted++;
    }

    public void markRejected(IngestGuard.RejectReason reason, String sample) {
        this.rejected++;
        this.rejectedByReason.merge(reason, 1, Integer::sum);
        int seen = sampleCount.merge(reason, 1, Integer::sum);
        if (seen <= MAX_SAMPLES_PER_REASON) {
            samples.add(reason.name() + ": " + (sample == null ? "" : truncate(sample, 120)));
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        String flat = value.replaceAll("\\s+", " ").trim();
        return flat.length() <= max ? flat : flat.substring(0, max) + "...";
    }

    public int getReceived() {
        return received;
    }

    public void setReceived(int received) {
        this.received = received;
    }

    public int getAccepted() {
        return accepted;
    }

    public void setAccepted(int accepted) {
        this.accepted = accepted;
    }

    public int getRejected() {
        return rejected;
    }

    public Map<IngestGuard.RejectReason, Integer> getRejectedByReason() {
        return rejectedByReason;
    }

    public List<String> getSamples() {
        return samples;
    }

    public List<BossJobItem> getAcceptedItems() {
        return acceptedItems;
    }

    /** 是否本批全部通过（无拒绝）。 */
    public boolean allAccepted() {
        return rejected == 0;
    }
}
