package com.smartrecruit.admin.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 投递漏斗分析结果（{@code GET /api/admin/application-funnel}，T16/P3）。
 *
 * <p>验收要求"数字必须与数据库 {@code GROUP BY status} 完全一致"。
 * 这里不是靠"两边算法写得一样"，而是靠<b>同源</b>：
 * {@link #statusFunnel} 的每一档计数、以及回给外部做对照的
 * {@link #rawGroupByStatus}，都来自同一条 {@code GROUP BY status} 的结果集。
 * 要让它们不一致，除非把服务端代码改掉。
 */
@Data
public class ApplicationFunnelResponse {

    private LocalDateTime generatedAt;

    /** 投递总数（与 {@code SELECT COUNT(*) FROM application} 一致）。 */
    private int total;

    /** 7 档漏斗，顺序固定（待投递 → 已忽略）。库里没有的状态补 0，不许缺档。 */
    private List<FunnelStage> statusFunnel = new ArrayList<>();

    /** 各来源渠道的通过情况。 */
    private List<SourcePassRate> sourcePassRate = new ArrayList<>();

    /** 原始 {@code GROUP BY status} 结果，格式 {@code 状态码 -> 条数}。给审计用，便于一眼比对。 */
    private Map<String, Integer> rawGroupByStatus = new LinkedHashMap<>();

    /** 库里出现、但不属于 7 个合法状态的值（正常应为空）。 */
    private Map<String, Integer> illegalStatusInDb = new LinkedHashMap<>();

    /** "通过"的判定口径说明，直接展示给看板的读者。 */
    private String passDefinition;

    /** 平均停留时长的口径说明。 */
    private String dwellDefinition;

    /** 一档漏斗。 */
    @Data
    public static class FunnelStage {
        private String status;
        private String label;
        private int count;

        /** 占总数的百分比，保留 1 位小数；总数为 0 时为 0.0。 */
        private BigDecimal percentage;

        /** 当前停在状态里的平均小时数；该档为 0 条时为 null。 */
        private BigDecimal avgHoursInStatus;

        /** 该档里有多少条已进入面试及以后（对"面试中/已offer"两档等于自身计数）。 */
        private int interviewReachedCount;

        /** 该档的下一跳合法状态（来自状态机，不是前端自己编的）。 */
        private List<String> nextStates = new ArrayList<>();

        private boolean terminal;
    }

    /** 一个来源渠道的通过率。 */
    @Data
    public static class SourcePassRate {
        private String source;
        private String label;
        private int total;

        /** 已进面试/已 offer 的条数。 */
        private int interviewReached;

        /** 通过率百分比，保留 1 位小数；total=0 时为 0.0。 */
        private BigDecimal passRate;

        private int rejected;

        /** 还在初步阶段（待投递/已投递/已查看）的条数。 */
        private int inProgress;
    }
}
