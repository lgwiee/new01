package com.smartrecruit.match.scoring;

import com.smartrecruit.match.scoring.model.SkillRelationRow;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code skill_relation} 关系图的内存表示。
 *
 * <p>为什么做成<b>无向（对称）</b>：表里存的是有向三元组（parent, child, type），
 * type=2 的"父子"方向有语义，但 type=1"同义"和 type=3"相关"本身是对称的。
 * 打分时只关心"这两个技能能不能互相顶一点分"，所以取两个方向的<b>最大值</b>作为
 * 权重。这样 Java 简历配 SpringCloud 岗位、以及反过来，都能拿到同一个部分分，
 * 不会因为表的书写方向不同而结果不一致（可复现要求）。
 *
 * <p><b>关系类型（relation_type）是真正参与打分的</b>：入图时把每条关系折算成
 * <b>有效权重 = 原始 weight × 关系类型系数</b>（同义 1.00 / 父子 0.92 / 相关 0.82，
 * 见 {@link MatchScoreConstants#relationTypeCoefficient}），打分只用有效权重。
 * 这样"同义"比"父子"比"相关"拿到更多分，与"按关系类型差异化给分"的口径一致。
 * 关系类型本身也保留在 {@link #relationType} 里供文案与自检使用。
 */
public final class SkillRelationGraph {

    /** skillId → (对端 skillId → 原始权重)，双向都填。 */
    private final Map<Long, Map<Long, BigDecimal>> adjacency = new HashMap<>();

    /** "小ID-大ID" → 折算后的有效权重（= 原始权重 × 关系类型系数）。打分只读这个。 */
    private final Map<String, BigDecimal> effectiveWeightByPair = new HashMap<>();

    /** "小ID-大ID" → relationType。**参与打分**（通过关系类型系数折算权重），并用于文案。 */
    private final Map<String, Integer> typeByPair = new HashMap<>();

    public SkillRelationGraph(List<SkillRelationRow> rows) {
        if (rows == null) {
            return;
        }
        for (SkillRelationRow row : rows) {
            if (row == null || row.getParentSkillId() == null || row.getChildSkillId() == null) {
                continue;
            }
            Long p = row.getParentSkillId();
            Long c = row.getChildSkillId();
            if (p.equals(c)) {
                continue;
            }
            BigDecimal w = row.getWeight() == null ? BigDecimal.ONE : row.getWeight();
            if (w.compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }

            // ★ 关系类型真正参与打分：有效权重 = 原始权重 × 类型系数。
            //   同义 1.00 / 父子 0.92 / 相关 0.82（见 MatchScoreConstants）。
            //   为什么做成系数而不是按类型给固定分：weight 已按类型分层且逐条按依据定，
            //   是更细的信号；类型只做结构性强弱的微调，避免丢掉同类型内部的强弱差别。
            BigDecimal coefficient = MatchScoreConstants.relationTypeCoefficient(row.getRelationType());
            BigDecimal effective = w.multiply(coefficient);

            // 取两个方向的最大有效权重，避免 (a,b) 与 (b,a) 同时存在时结果依赖遍历顺序
            put(p, c, effective);
            put(c, p, effective);

            String key = pairKey(p, c);

            // 有效权重：同 pair 多条关系时取最大
            BigDecimal existEff = effectiveWeightByPair.get(key);
            if (existEff == null || effective.compareTo(existEff) > 0) {
                effectiveWeightByPair.put(key, effective);
            }

            // 关系类型：取"最强"的那条（同义 1 < 父子 2 < 相关 3，所以取最小值）——
            // 与 weight 的取最大方向一致：同一对技能有多条关系时，按对候选人最有利的一条算。
            Integer exist = typeByPair.get(key);
            if (exist == null || row.getRelationType() == null || row.getRelationType() < exist) {
                if (row.getRelationType() != null) {
                    typeByPair.put(key, row.getRelationType());
                }
            }
        }
    }

    private void put(Long a, Long b, BigDecimal w) {
        Map<Long, BigDecimal> inner = adjacency.computeIfAbsent(a, k -> new HashMap<>());
        BigDecimal old = inner.get(b);
        if (old == null || w.compareTo(old) > 0) {
            inner.put(b, w);
        }
    }

    private static String pairKey(Long a, Long b) {
        return a < b ? a + "-" + b : b + "-" + a;
    }

    /**
     * 取 {@code skillId} 与 {@code candidates} 中任意一个技能的最大关联权重。
     *
     * @return 无任何关联时返回 {@link BigDecimal#ZERO}
     */
    public BigDecimal maxWeightTo(Long skillId, Iterable<Long> candidates) {
        Map<Long, BigDecimal> inner = adjacency.get(skillId);
        if (inner == null || inner.isEmpty() || candidates == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal best = BigDecimal.ZERO;
        for (Long candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            BigDecimal w = inner.get(candidate);
            if (w != null && w.compareTo(best) > 0) {
                best = w;
            }
        }
        return best;
    }

    /** 取与 {@code skillId} 权重最大的那个对端技能 ID，没有则返回 null。用于文案。 */
    public Long bestPartnerTo(Long skillId, Iterable<Long> candidates) {
        Map<Long, BigDecimal> inner = adjacency.get(skillId);
        if (inner == null || inner.isEmpty() || candidates == null) {
            return null;
        }
        BigDecimal best = BigDecimal.ZERO;
        Long bestId = null;
        for (Long candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            BigDecimal w = inner.get(candidate);
            if (w != null && w.compareTo(best) > 0) {
                best = w;
                bestId = candidate;
            }
        }
        return bestId;
    }

    public Integer relationType(Long a, Long b) {
        if (a == null || b == null) {
            return null;
        }
        return typeByPair.get(pairKey(a, b));
    }

    public int size() {
        return typeByPair.size();
    }
}
