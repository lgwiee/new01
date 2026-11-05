package com.smartrecruit.common.enums;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 投递流水线的状态字典 —— P3「状态只能是这 7 个」的**唯一收口处**。
 *
 * <p>放在 {@code common} 而不是某个服务里，是因为两端都要用它：
 * match-service 写投递（CRUD + 迁移校验），admin-service 读投递（漏斗分析）。
 * 常量类只放一处，才谈得上"禁止散落魔法值"。
 *
 * <p>库里存 {@code code}（英文大写），接口同时回 {@code code} 与 {@code label}（中文）。
 * 这样做的原因见建表脚本 {@code p3_application_story.sql} 的文件头说明。
 *
 * <p><b>状态机</b>（单向，只能沿着这些箭头走）：
 * <pre>
 *   PENDING ──→ APPLIED ──→ VIEWED ──→ INTERVIEWING ──→ OFFER
 *      │           │           │            │
 *      │           ├───────────┼────────────┼──→ REJECTED
 *      └───────────┴───────────┴────────────┴──→ IGNORED
 *
 *   OFFER / REJECTED / IGNORED 是终态：进去之后不能再改（"已拒绝"不能再变"面试中"）。
 * </pre>
 */
public enum ApplicationStatus {

    PENDING("待投递", "刚加进流水线，还没把简历投出去"),
    APPLIED("已投递", "简历已投出，等待对方处理"),
    VIEWED("已查看", "对方已查看简历，还没给结论"),
    INTERVIEWING("面试中", "已进入面试流程"),
    OFFER("已offer", "已收到录用意向"),
    REJECTED("已拒绝", "对方明确拒绝"),
    IGNORED("已忽略", "自己决定不跟进了");

    /** 库里存的英文码，与 {@link #name()} 同值，单独给出来是为了让"存的是哪一列"在代码里显式可见。 */
    private final String code;

    /** 界面展示用的中文标签。 */
    private final String label;

    /** 状态含义的一句话说明，前端可直接当 tooltip。 */
    private final String description;

    ApplicationStatus(String label, String description) {
        this.code = name();
        this.label = label;
        this.description = description;
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    public String getDescription() {
        return description;
    }

    // ============================ 状态机 ============================

    /**
     * 允许的迁移。键是当前状态，值是"下一步能去哪"。
     *
     * <p>为什么用静态块而不是写在枚举构造器里：Java 不允许在枚举常量的构造参数里
     * 前向引用同一枚举的其他常量（PENDING 声明时 APPLIED 还没初始化）。
     */
    private static final Map<ApplicationStatus, Set<ApplicationStatus>> TRANSITIONS;

    static {
        Map<ApplicationStatus, Set<ApplicationStatus>> map = new EnumMap<>(ApplicationStatus.class);
        map.put(PENDING, EnumSet.of(APPLIED, IGNORED));
        map.put(APPLIED, EnumSet.of(VIEWED, INTERVIEWING, REJECTED, IGNORED));
        map.put(VIEWED, EnumSet.of(INTERVIEWING, REJECTED, IGNORED));
        map.put(INTERVIEWING, EnumSet.of(OFFER, REJECTED, IGNORED));
        // 终态：三条都不给出口，"已拒绝不能变面试中"这条约束就是在这里落地的。
        map.put(OFFER, EnumSet.noneOf(ApplicationStatus.class));
        map.put(REJECTED, EnumSet.noneOf(ApplicationStatus.class));
        map.put(IGNORED, EnumSet.noneOf(ApplicationStatus.class));
        TRANSITIONS = Collections.unmodifiableMap(map);
    }

    /**
     * 是否"已经拿到面试机会"—— 漏斗里"各来源通过率"的分子口径。
     *
     * <p>只算 {@link #INTERVIEWING} 与 {@link #OFFER}，<b>不算</b> {@link #VIEWED}：
     * "被看了一眼"不等于通过筛选，把它算进去会把通过率虚高一截。
     *
     * <p>口径限制（毕业设计里要写清楚）：本系统只存**当前状态**、不存状态变更流水，
     * 所以通过率是"当前处于面试及以后的比例"，而不是"历史上曾经进过面试的比例"。
     * 一个现在停在 VIEWED 的投递将来可能变 INTERVIEWING，那会让通过率上升 ——
     * 这使得数字**只增不减地趋近真实值**，不会虚高，是可以接受的方向。
     */
    public boolean isInterviewReached() {
        return this == INTERVIEWING || this == OFFER;
    }

    /**
     * 是否还在"初步阶段"（流水线前端，还没出结果）。
     *
     * <p>= 待投递 / 已投递 / 已查看。漏斗按来源统计时，"进行中"这一档就用它 ——
     * 它和 {@link #isInterviewReached()}、{@link #REJECTED} 三档互斥且覆盖全部非忽略状态，
     * 保证"总数 = 通过 + 被拒 + 进行中"这个等式在任何数据下都成立（被忽略的单独算）。
     */
    public boolean isInProgress() {
        return this == PENDING || this == APPLIED || this == VIEWED;
    }

    /** 是否为终态（进去就出不来）。 */
    public boolean isTerminal() {
        return TRANSITIONS.getOrDefault(this, EnumSet.noneOf(ApplicationStatus.class)).isEmpty();
    }

    /** 从当前状态出发，一步能到达的状态（不含它自己）。 */
    public Set<ApplicationStatus> nextStates() {
        return TRANSITIONS.getOrDefault(this, EnumSet.noneOf(ApplicationStatus.class));
    }

    /**
     * 状态迁移校验：从 {@code this} 变成 {@code target} 是否合法。
     *
     * <p>{@code target == this} 视为**合法**（幂等）：前端重复提交同一个状态、
     * 或者用户点了一个已经是当前状态的按钮，不该报错。真正的非法迁移是
     * "已拒绝 → 面试中"这种跨档跳变，也包含"已投递 → 待投递"这种回退。
     */
    public boolean canTransitTo(ApplicationStatus target) {
        if (target == null) {
            return false;
        }
        if (target == this) {
            return true;
        }
        return nextStates().contains(target);
    }

    /** 拒绝迁移时给用户看的原因，例如：已拒绝 不能改成 面试中（已拒绝 已是终态）。 */
    public String rejectReason(ApplicationStatus target) {
        if (target == null) {
            return "目标状态为空";
        }
        if (isTerminal()) {
            return label + " 已是终态，不能再改成 " + target.getLabel();
        }
        return label + " 只能改成 " + nextStates().stream()
                .map(ApplicationStatus::getLabel)
                .collect(Collectors.joining(" / "))
                + "，不能改成 " + target.getLabel();
    }

    // ============================ 解析与枚举 ============================

    /** 固定顺序的 7 个状态，漏斗按这个顺序逐档补齐（缺的补 0，不许少档）。 */
    public static List<ApplicationStatus> ordered() {
        return List.of(PENDING, APPLIED, VIEWED, INTERVIEWING, OFFER, REJECTED, IGNORED);
    }

    /**
     * 解析一个状态值：英文码（忽略大小写、忽略首尾空格）或中文标签都认。
     *
     * @return 认不出来返回 {@code null} —— 调用方据此判定"状态非法值"，
     *         而不是悄悄兜底成某个默认状态（那会把脏数据洗成合法数据，掩盖问题）。
     */
    public static ApplicationStatus of(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        for (ApplicationStatus status : values()) {
            if (status.code.equalsIgnoreCase(trimmed) || status.label.equals(trimmed)) {
                return status;
            }
        }
        return null;
    }

    /** 这个字符串是不是 7 个合法状态之一。 */
    public static boolean isValid(String raw) {
        return of(raw) != null;
    }

    /** 便于"状态非法值"检查：SQL 侧可以直接拼 {@code status NOT IN ('PENDING', ...)}。 */
    public static List<String> codes() {
        return ordered().stream().map(ApplicationStatus::getCode).collect(Collectors.toList());
    }

    /** 前端下拉框用：[{code, label, description, terminal}]。 */
    public static List<Map<String, Object>> options() {
        return ordered().stream().map(status -> {
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("code", status.code);
            option.put("label", status.label);
            option.put("description", status.description);
            option.put("terminal", status.isTerminal());
            option.put("nextStates", status.nextStates().stream()
                    .map(ApplicationStatus::getCode).collect(Collectors.toList()));
            return option;
        }).collect(Collectors.toList());
    }

    @Override
    public String toString() {
        return code;
    }

    /** 大小写无关的码比较，供少数拿字符串比对的场景用。 */
    public boolean is(String raw) {
        return raw != null && code.equals(raw.trim().toUpperCase(Locale.ROOT));
    }
}
