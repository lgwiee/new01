package com.smartrecruit.job.credibility;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.company.CompanyVerification;
import com.smartrecruit.job.company.CompanyVerifyService;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.employer.EmployerTypeClassifier;
import com.smartrecruit.job.employer.EmployerTypeResult;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.SpiderLogMapper;
import com.smartrecruit.job.util.JobDescriptionParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T92：可信度结论的<b>落库与复用</b>。
 *
 * <p><b>为什么需要它</b>：T92 之前，{@code credibility_level} 与信号清单每次请求都现算
 * —— 列表一页要算 10~50 条、统计要算全库 892 条，实测 {@code /credibility-stats}
 * 1142ms，而同样的分布走 SQL 只要 219ms。差的那 900ms 全是"把同一套规则对同一批
 * 文本反复跑"。改成入库时算一次、之后只读，统计就只剩一次全表扫描。
 *
 * <p><b>库里的值一律按"缓存"对待，不是"事实"</b>。它会因为两个原因过期：
 * <ol>
 *   <li><b>工商核验</b>（T29）：用户在管理端点一次核验，这家公司所有岗位的等级都可能变。
 *       判据是 {@code company_verify_cache.checked_at > job.credibility_computed_at}，
 *       成立就重算 —— 这也是 {@code credibility_computed_at} 这一列存在的唯一理由。
 *       没有它，"这条是核验前算的"就无从判断，只会安静地错下去。</li>
 *   <li><b>跨岗位统计变化</b>（同公司同名岗位数、spider_log 覆盖）：新岗位入库会改变别人的
 *       {@code DUP_COMPANY_MANY_POSTS}。这一项<b>刻意不触发重算</b> —— 它只在达到阈值时才影响
 *       结论，影响面极小，而"每入库一条就重算全库"的代价完全不成比例。
 *       想强制刷新就跑一次回填端点（它会重算全部）。</li>
 * </ol>
 *
 * <p><b>入库时序有个必须遵守的顺序</b>：先 {@code insert} 拿 id → 再存技能 → 最后才调本类计算。
 * 反过来的话，新岗位还没 id、技能数为 0，会误命中 {@code NO_SKILL_TAGS}，
 * 落一个跟实际不符的结论下去（这属于"静默错误"，最难查）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CredibilityPersistenceService {

    private final JobMapper jobMapper;
    private final SpiderLogMapper spiderLogMapper;
    private final CompanyVerifyService companyVerifyService;
    private final ObjectMapper objectMapper;
    /** T95 任务2：读路径缓存 buildContext 用。岗位数据一变 poolVersion 必 bump，缓存自动失效。 */
    private final JobCacheService jobCache;

    /** 回填一次最多处理多少条。留上限是为了让端点能在超时前返回、可分多次跑完。 */
    public static final int BACKFILL_MAX_BATCH = 500;

    // ==================== 上下文 ====================

    /**
     * 跨岗位数据上下文（技能数 / 同名岗位数 / 采集 url 全集）。
     *
     * <p>从 {@code JobServiceImpl#buildContext} 搬到这里，是为了让"入库时算"与
     * "列表时算"用的是<b>同一份构建逻辑</b> —— 两处各写一遍迟早漂移，
     * 表现为"新采进来的岗位和老岗位等级对不上"。
     */
    public CredibilityContext buildContext() {
        return CredibilityContext.of(
                jobMapper.countSkillsByJob(),
                jobMapper.countDuplicatePosts(CredibilityConstants.DUP_POSTS_THRESHOLD),
                spiderLogMapper.selectAllUrlHashes()
        );
    }

    // ==================== 读路径上下文缓存（T95 任务2） ====================

    /**
     * T95 任务2：读路径（列表 / 详情 / 统计）用的「跨岗位上下文」。
     *
     * <p>原实现每次列表请求都重算 3 条 SQL（countSkillsByJob 全表扫描 +
     * countDuplicatePosts 全表扫描 + selectAllUrlHashes），这是 size=20 这类小页
     * 固定开销的主要来源。上下文只随岗位数据变化，而变化时 {@code job:pool:version}
     * 必然 bump（入库 / 上下线 / 投稿都会 bump），所以按 poolVersion 缓存即可：
     * 数据不变 → 复用；数据一变 → 缓存键变 → 重新构建。评分结论与 GT 口径逐字不变。
     *
     * <p>缓存只放一条（当前版本），用 synchronized 保护读写；池版本变化即换键，
     * 不会读到上一个版本的过期上下文。Redis 不可用时 poolVersion 取不到 → 退化为实时构建，
     * 绝不因为缓存组件不可用让接口 500。
     */
    private final Object ctxLock = new Object();
    private String ctxCacheKey;
    private CredibilityContext ctxCacheValue;

    public CredibilityContext buildContextForRead() {
        String v = safePoolVersion();
        if (v != null) {
            synchronized (ctxLock) {
                if (v.equals(ctxCacheKey) && ctxCacheValue != null) {
                    return ctxCacheValue;
                }
            }
        }
        CredibilityContext ctx = buildContext();
        if (v != null) {
            synchronized (ctxLock) {
                ctxCacheKey = v;
                ctxCacheValue = ctx;
            }
        }
        return ctx;
    }

    private String safePoolVersion() {
        try {
            String v = jobCache.poolVersion();
            // poolVersion() 在 Redis 异常时返回 "unavailable"，这种 sentinel 不应作为缓存键。
            return (v == null || "unavailable".equals(v)) ? null : v;
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 写入路径 ====================

    /**
     * 批量计算并落库（入库链路用）。
     *
     * <p>上下文只构建一次：{@code countSkillsByJob} 这类查询是全表扫描，
     * 放进循环就是"入库 30 条 = 90 次全表扫描"。
     */
    public void computeAndPersistAll(List<Job> jobs) {
        if (jobs == null || jobs.isEmpty()) {
            return;
        }
        CredibilityContext ctx = buildContext();
        // 核验缓存按公司名去重后再查：同一批数据里重复公司很常见，
        // 不去重就是同一家查几十遍。
        Map<String, CompanyVerification> verifications = new LinkedHashMap<>();
        List<String> names = new ArrayList<>();
        for (Job job : jobs) {
            String name = job.getCompanyName();
            if (name != null && !name.isBlank() && !verifications.containsKey(name)) {
                verifications.put(name, null);
                names.add(name);
            }
        }
        verifications.putAll(companyVerifyService.loadCachedBatch(names));

        int ok = 0;
        int failed = 0;
        for (Job job : jobs) {
            try {
                evaluateAndPersist(job, ctx, verifications.get(job.getCompanyName()));
                ok++;
            } catch (RuntimeException e) {
                // 落库失败绝不能让"入库"这个主流程失败：岗位已经写进去了，
                // 可信度只是缓存值，读的时候会自动回退实时计算。
                failed++;
                log.warn("可信度落库失败（读取时将实时计算）：jobId={}, {}", job.getId(), e.getMessage());
            }
        }
        log.info("可信度入库预计算完成：成功 {} 条，失败 {} 条", ok, failed);
    }

    /** 单条计算并落库。 */
    public void computeAndPersist(Job job) {
        if (job == null || job.getId() == null) {
            return;
        }
        evaluateAndPersist(job, buildContext(), companyVerifyService.loadCached(job.getCompanyName()));
    }

    // ==================== 读取路径 ====================

    /**
     * 读取路径（默认：需要 signals）。保留旧签名，语义不变。
     *
     * @see #fillFromCacheOrCompute(Job, CredibilityContext, CompanyVerification, boolean)
     */
    public boolean fillFromCacheOrCompute(Job job, CredibilityContext ctx, CompanyVerification verification) {
        return fillFromCacheOrCompute(job, ctx, verification, true);
    }

    /**
     * 读取路径：能用库值就用，不能用就现算并顺手写回。
     *
     * <p><b>T94 修正</b>：列表路径（{@code JobServiceImpl#decorate}）走的是
     * {@code jobListColumns}——它<b>故意不 SELECT {@code credibility_signals}</b>
     * （那列平均 1~2KB/条，列在列表响应里用不到，T92 优化掉的）。
     * 旧实现里 {@code usable()} 要求 {@code credibility_signals_json != null}，
     * 于是列表每行都拿不到 signals → 判定"没缓存" → 每行都走
     * {@code evaluateAndPersist()}：500 行 = 500 次全量评估 + 500 次 UPDATE。
     * 这正是 {@code /api/job/list?size=500} 实测 3379ms 的元凶。</p>
     *
     * <p>列表 VO（{@code JobListItemVO}）只消费 {@code credibilityLevel}，根本不读 signals，
     * 所以列表路径传 {@code needSignals=false}：只要 {@code credibility_level} +
     * {@code credibility_computed_at} 在（T92 已全量回填），就直接命中缓存、<b>零重算、零回写</b>。
     * 详情/统计等需要 signals 的调用仍传 {@code true}，行为与改前逐字一致。</p>
     *
     * @param needSignals 是否要求 signals 列也命中才算缓存有效；列表路径传 false
     * @return true = 命中库值（没跑评估器）；false = 现算并已回写
     */
    public boolean fillFromCacheOrCompute(Job job, CredibilityContext ctx, CompanyVerification verification, boolean needSignals) {
        if (job == null) {
            return false;
        }
        if (usable(job, verification, needSignals)) {
            // 只有需要 signals 时才反序列化；列表路径不需要，跳过（省一次 Jackson 解析/行）。
            if (needSignals) {
                job.setCredibilitySignals(parseSignals(job.getCredibilitySignalsJson()));
            }
            return true;
        }
        evaluateAndPersist(job, ctx, verification);
        return false;
    }

    /**
     * 库里的这份结论还能不能用。
     *
     * <p>判据（{@code needSignals=false} 时的列表口径）：
     * 等级或计算时刻为空（老数据 / 还没回填）→ 不能用；
     * 否则若工商核验比计算时刻新 → 不能用（输入变了，等级要重算）；
     * 其余都算可用。</p>
     *
     * <p>{@code needSignals=true} 时额外要求 {@code credibility_signals_json} 非空——
     * 那是 signals 的序列化源，详情/统计路径需要它，但列表路径不需要。</p>
     */
    private boolean usable(Job job, CompanyVerification verification, boolean needSignals) {
        if (job.getCredibilityLevel() == null || job.getCredibilityComputedAt() == null) {
            return false;
        }
        if (needSignals && job.getCredibilitySignalsJson() == null) {
            return false;
        }
        if (verification == null || verification.getCheckedAt() == null) {
            return true;
        }
        return !verification.getCheckedAt().isAfter(job.getCredibilityComputedAt());
    }

    // ==================== 回填 ====================

    /**
     * 一次性回填：把 {@code credibility_signals IS NULL} 的存量岗位算一遍。
     *
     * <p><b>幂等</b>：只挑 signals 为空的，重复执行不会重算已算过的，
     * 也不会产生重复行。跑第二次应当返回 {@code handled=0}。
     *
     * @param limit 本次最多处理条数（超过 {@link #BACKFILL_MAX_BATCH} 按上限截断）
     * @return 本次实际写入的条数
     */
    public int backfill(int limit) {
        int size = limit <= 0 ? BACKFILL_MAX_BATCH : Math.min(limit, BACKFILL_MAX_BATCH);
        List<Job> pending = jobMapper.selectList(new QueryWrapper<Job>()
                .isNull("credibility_signals")
                .last("LIMIT " + size));
        if (pending.isEmpty()) {
            return 0;
        }
        computeAndPersistAll(pending);
        return pending.size();
    }

    /** 还剩多少条没算（给端点回执用，也便于验收时看进度）。 */
    public long pendingBackfillCount() {
        Long n = jobMapper.selectCount(new QueryWrapper<Job>().isNull("credibility_signals"));
        return n == null ? 0L : n;
    }

    // ==================== 内部 ====================

    private void evaluateAndPersist(Job job, CredibilityContext ctx, CompanyVerification verification) {
        JobDescriptionParser.ParsedDescription parsed =
                JobDescriptionParser.parse(job.getDescription());
        EmployerTypeResult employerType = EmployerTypeClassifier.classify(
                job.getTitle(), job.getCompanyName(), job.getIndustry(), job.getDescription(), parsed);
        CredibilityResult result = CredibilityEvaluator.evaluate(
                job, employerType, parsed, ctx, verification);

        // 身份标签顺手补上：它本来就是这次评估的输入，白算一遍不划算。
        if (job.getEmployerType() == null) {
            job.setEmployerType(employerType.getType());
        }
        if (job.getEmployerTypeLabel() == null) {
            job.setEmployerTypeLabel(employerType.getLabel());
        }

        job.setCredibilityLevel(result.getLevel());
        job.setCredibilityScore(result.getScore());
        job.setCredibilitySignals(result.getSignals());
        job.setCredibilitySignalsJson(serializeSignals(result.getSignals()));
        LocalDateTime computedAt = LocalDateTime.now();
        job.setCredibilityComputedAt(computedAt);

        // 走显式 SQL（CAST AS JSON）而不是 updateById —— JSON 列走 setString 会被
        // MySQL 以 binary 字符集拒绝，见 JobMapper#updateCredibility 的注释。
        // 只写这三列，这条岗位的其他字段不会被碰到。
        jobMapper.updateCredibility(job.getId(), job.getCredibilityLevel(),
                job.getCredibilitySignalsJson(), computedAt);
    }

    private String serializeSignals(List<CredibilitySignal> signals) {
        if (signals == null || signals.isEmpty()) {
            return "[]";
        }
        try {
            return objectMapper.writeValueAsString(signals);
        } catch (Exception e) {
            // 序列化失败不该让整条岗位入库失败：写空数组，
            // 读取时反序列化回空 → 视为"没算过"→ 实时计算兜底。
            log.warn("信号清单序列化失败，落空数组：{}", e.getMessage());
            return "[]";
        }
    }

    /**
     * 反序列化库里的信号清单。
     *
     * <p>T92b 起改为 public：{@code credibilityStats()} 的冷路径直接读
     * {@code credibility_signals} 列数信号命中数，需要和入库时共用同一套解析 ——
     * 两处各写一份 Jackson 配置迟早会漂移（字段名/空值策略不一致 = 统计数对不上）。
     *
     * <p>解析失败按"没算过"返回空列表而不是抛异常：一条坏 JSON 不该让整个统计接口 500。
     */
    public List<CredibilitySignal> parseSignals(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<CredibilitySignal>>() { });
        } catch (Exception e) {
            log.warn("信号清单反序列化失败（按未命中处理）：{}", e.getMessage());
            return Collections.emptyList();
        }
    }
}
