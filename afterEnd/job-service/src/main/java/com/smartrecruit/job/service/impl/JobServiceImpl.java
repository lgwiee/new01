package com.smartrecruit.job.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.common.enums.NotificationType;
import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.company.CompanyVerification;
import com.smartrecruit.job.company.CompanyVerifyService;
import com.smartrecruit.job.credibility.CredibilityConstants;
import com.smartrecruit.job.credibility.CredibilityContext;
import com.smartrecruit.job.credibility.CredibilityEvaluator;
import com.smartrecruit.job.credibility.CredibilityPersistenceService;
import com.smartrecruit.job.credibility.CredibilityResult;
import com.smartrecruit.job.credibility.CredibilitySignal;
import com.smartrecruit.job.dto.CredibilityReportResponse;
import com.smartrecruit.job.dto.CredibilityStatsResponse;
import com.smartrecruit.job.dto.DataQualityResponse;
import com.smartrecruit.job.dto.CompanyVerifyBatchResponse;
import com.smartrecruit.job.dto.CompanyVerifyQuotaResponse;
import com.smartrecruit.job.dto.CompanyVerifyRequest;
import com.smartrecruit.job.dto.EmployerStatsResponse;
import com.smartrecruit.job.dto.FilterOptionsResponse;
import com.smartrecruit.job.dto.FreshnessStatsResponse;
import com.smartrecruit.job.dto.JobDetailResponse;
import com.smartrecruit.job.dto.JobDuplicateVO;
import com.smartrecruit.job.dto.JobListItemVO;
import com.smartrecruit.job.dto.JobListPageVO;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.employer.EmployerTypeClassifier;
import com.smartrecruit.job.employer.EmployerTypeConstants;
import com.smartrecruit.job.employer.EmployerTypeResult;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.entity.JobSkill;
import com.smartrecruit.common.utils.TitleFilterRule;
import com.smartrecruit.job.exception.OfflineSweepGuardException;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import com.smartrecruit.job.mapper.NotificationMapper;
import com.smartrecruit.job.mapper.SkillTagMapper;
import com.smartrecruit.job.mapper.SpiderLogMapper;
import com.smartrecruit.job.mapper.TitleFilterRuleMapper;
import com.smartrecruit.job.service.JobService;
import com.smartrecruit.job.util.CityCatalog;
import com.smartrecruit.job.util.FreshnessUtils;
import com.smartrecruit.job.util.JobDescriptionParser;
import com.smartrecruit.job.util.JobListAggregator;
import com.smartrecruit.job.util.OfficialRegionCatalog;
import com.smartrecruit.job.util.ProvinceCityCatalog;
import com.smartrecruit.job.util.RefreshConstants;
import com.smartrecruit.job.util.RefreshKeywordExtractor;
import com.smartrecruit.job.util.RelevanceMatcher;
import com.smartrecruit.common.utils.TitleFlagMatcher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

@Slf4j
@Service
@RequiredArgsConstructor
public class JobServiceImpl implements JobService {

    private final JobMapper jobMapper;
    private final JobSkillMapper jobSkillMapper;
    private final SkillTagMapper skillTagMapper;
    private final SpiderLogMapper spiderLogMapper;
    /** T29：工商主体核验。注意它<b>只在用户主动触发时</b>才会调外部工具。 */
    private final CompanyVerifyService companyVerifyService;
    /**
     * T78 ④-5：投稿审核结果的通知写入。
     *
     * <p>它直连的是 {@code notification} 表（业务上归 match-service）——
     * 为什么在"不引依赖 / 不改表"下只能这么走，见 {@link NotificationMapper} 的类注释。
     */
    private final NotificationMapper notificationMapper;
    /**
     * T92：可信度结论的落库与复用。
     * 它是"列表不再逐条重算"的关键 —— 见本类的类注释与 {@code decorate} 的改写说明。
     */
    private final CredibilityPersistenceService credibilityPersistence;
    /** T92：筛选项与统计的缓存（Redis 不可用时自动退化成不缓存）。 */
    private final JobCacheService jobCache;
    /** T201：标题标记规则（只读；表未建时降级成"无规则"，不让列表接口 500）。 */
    private final TitleFilterRuleMapper titleFilterRuleMapper;

    // ==================== T146：列表优化开关与缓存 ====================

    /** 任务1 开关：credibilityLevel 是否下推到 SQL。默认开；设为 false 退回内存过滤（行为逐字一致）。 */
    @Value("${job.list.credibility-pushdown.enabled:true}")
    private boolean credibilityPushdownEnabled;

    /** 任务2：列表聚合结果缓存 TTL（秒）。30–60s 区间，默认 45s。 */
    @Value("${job.list.cache.ttl-seconds:45}")
    private int listCacheTtlSeconds;

    // ==================== T149：薪资筛选走数值列 ====================

    /**
     * T149 开关：薪资五档是否改走 {@code job.salary_min_k}。
     *
     * <p><b>默认 true</b>（新口径）。设为 false 时 SQL 退回 T134 的 REGEXP 分支
     * （{@code salaryTierLegacy}），两者拼出的 WHERE 只差"下限从哪来"，**结果集逐条相同**
     * （实测五档行数 / 集合 / 排序后 id 序列 MD5 全一致，见 T149 交付报告）。
     *
     * <p><b>⚠️ 一处与 T149 之前不同的地方（已与 DSH 确认）</b>：旧分支里
     * {@code CAST(REGEXP_SUBSTR(...) AS DECIMAL)} 在 MySQL 8.0.17 会丢小数
     * （{@code 1.5-2万} 被算成 10K，真实 15K）。T149 顺手修掉了这个 CAST，
     * 所以 <b>false 不再是"改前的逐字复刻"，而是"旧写法 + 正确精度"</b>。
     * 要回到真正的改前行为只能 git 回退代码，而不是关开关。
     *
     * <p>为什么不做成请求参数：它决定的是"这段 SQL 怎么写"，属于部署期配置；
     * 放进 query string 等于让任何人随时切换两套实现，灰度就失去意义了。
     */
    @Value("${job.filter.salary-numeric.enabled:true}")
    private boolean salaryNumericFilterEnabled;

    // ==================== T160：薪资"区间重叠判定" ====================

    /**
     * T160 开关：薪资五档是否改成"区间重叠判定"。<b>默认 false</b>。
     *
     * <p>false（默认）= 现状"按下限归桶"，与 T160 之前<b>逐字一致</b>：
     * SQL 落到 {@code salaryTierNumeric}（或 {@code salaryTierLegacy}，取决于上面那个开关）。
     *
     * <p>true = 走 {@code salaryTierNumericOverlap}：档位 {@code [lo, hi)} 与岗位
     * {@code [min_k, max_k]} 有交集就算命中：
     * {@code min_k < hi AND (max_k >= lo OR max_k IS NULL)}。
     * 语义差别只有一句话 —— 用户按"10-15K"筛时，8-13K 的岗位<b>确实可能</b>给到 10-13K，
     * 按 min 归桶会把它藏起来。代价是同一岗位会同时出现在相邻两档（这才是"重叠"的意思）。
     *
     * <p><b>为什么默认关</b>：它会改变结果集（同一查询的条数变多），
     * 属于"口径变更"，必须先能一键回到旧口径再上线。工单明确要求默认 false。
     *
     * <p><b>与 {@link #salaryNumericFilterEnabled} 的耦合</b>：overlap 分支读的就是
     * {@code salary_min_k / salary_max_k} 两列，所以它隐含"数值列已回填"这个前提
     * （与 numeric 分支同一前提）。XML 里 overlap 排在最前，两个开关都开时 overlap 优先，
     * 只开 overlap 也能用 —— 配错只会"更宽"，不会报错。
     *
     * <p><b>为什么不放进请求参数</b>：与 salary-numeric 同理，它决定"这段 SQL 怎么写"，
     * 是部署期配置。放进 query string 等于让任何人随时切换两套口径。
     */
    @Value("${job.filter.salary-overlap.enabled:false}")
    private boolean salaryOverlapFilterEnabled;

    /** T146 任务2：列表缓存命中/未命中计数（INFO 日志按累计命中率输出，便于验收）。 */
    private final AtomicLong listCacheHits = new AtomicLong();
    private final AtomicLong listCacheMisses = new AtomicLong();

    /**
     * T191：把 {@code province} 展开成该省的城市集合，交给 SQL 走<b>前缀 OR</b>。
     *
     * <p>返回 {@code null} = 没选省（SQL 不拼任何条件，行为与改前逐字一致）。
     * 返回<b>空集合</b> = 选了一个已知但库里暂无岗位的省 —— 这个区别很重要：
     * 若空集合也让 SQL「不拼条件」，用户筛「西藏自治区」会得到全量 1958 条，
     * 比报错还难查。XML 里对空集合显式拼 {@code AND 1 = 0}。
     *
     * <p>未知省正常由 Controller 挡成 400；这里仍兜一层空集合（service 也可能被
     * 内部调用方直接调到），保证任何路径都不会「筛了等于没筛」。
     */
    private List<String> provinceCitiesOf(JobQueryRequest request) {
        String province = blankToNull(request.getProvince());
        if (province == null) {
            return null;
        }
        List<String> cities = ProvinceCityCatalog.citiesOf(province);
        return cities == null ? List.of() : cities;
    }

    @Override
    public JobListPageVO searchJobs(JobQueryRequest request) {
        int pageNo = Math.max(1, request.getPage() != null ? request.getPage() : 1);
        int size = Math.max(1, request.getSize() != null ? request.getSize() : 10);

        // T117：null = 没传 = 默认聚合（列表页默认不该出现 4 张一模一样的卡）。
        // 只有**显式**传 dedupe=false 才回到逐行行为 —— 这是回退开关，
        // 出问题时前端改一个参数即可，不用重新编译部署。
        boolean dedupe = !Boolean.FALSE.equals(request.getDedupe());

        // T146 任务2：列表聚合结果短 TTL 缓存。
        // key 含全部影响结果的输入（page/size/keyword/city/district/experience/salary/
        // education/industry/companyScale/employerType/credibilityLevel/source/dedupe/sortBy）
        // + poolVersion；poolVersion 一变（入库/上下线/投稿都会 bump）即换键，旧键自然失效。
        // Redis 不可用（poolVersion 取不到）时 key=null → 不缓存，退化为实时计算。
        String poolVersion = safePoolVersion();
        String cacheKey = (poolVersion != null) ? jobCache.listCacheKey(request, poolVersion) : null;
        if (cacheKey != null) {
            JobListPageVO cached = jobCache.get(cacheKey, JobListPageVO.class);
            if (cached != null) {
                long hits = listCacheHits.incrementAndGet();
                log.info("[LIST-CACHE] HIT key={} hits={} misses={} hitRate={}%",
                        cacheKey, hits, listCacheMisses.get(), listCacheHitRate());
                return cached;
            }
            listCacheMisses.incrementAndGet();
        }

        JobListPageVO result;
        if (!dedupe) {
            IPage<JobListItemVO> legacy = searchJobsLegacy(request, pageNo, size);
            // 不聚合时两个总数字面相同：total 是卡片数、rawTotal 是行数，
            // 此刻"一张卡 = 一行"，两个值就是同一个数。前端据此可以判断没有发生合并。
            result = JobListPageVO.of(legacy.getRecords(), legacy.getTotal(), legacy.getTotal(),
                    legacy.getCurrent(), legacy.getSize(), false);
        } else {
            result = searchJobsDeduped(request, pageNo, size);
        }

        // T201：当前页逐条判定 + 行口径统计 + 请求回显。
        // 必须在写缓存之前做，否则缓存里存的是没有 matchScope/relevance 的旧对象；
        // 缓存 key 已含三个新参数（JobCacheService.listCacheKey），不同口径不会串。
        decorateT201(result, request);

        if (cacheKey != null) {
            jobCache.set(cacheKey, result, Duration.ofSeconds(listCacheTtlSeconds));
        }
        return result;
    }

    // ==================== T201：相关性判定 / 标记 / 统计 ====================

    /**
     * 归一 keywordScope：没传 / 空串 / 非法值都按 {@code all}。
     * Controller 已把非法值挡成 400，这里是 Service 被内部调用方直接调到时的兜底。
     */
    private static String t201Scope(JobQueryRequest request) {
        RelevanceMatcher.KeywordScope scope =
                RelevanceMatcher.KeywordScope.from(request.getKeywordScope());
        return (scope == null ? RelevanceMatcher.KeywordScope.ALL : scope).value();
    }

    /** 「只看标题命中」：null / false 都按 false（默认全部显示，一行不删）。 */
    private static Boolean t201OnlyTitle(JobQueryRequest request) {
        return Boolean.TRUE.equals(request.getOnlyTitleMatch());
    }

    /**
     * 聚合路径的组顺序：相关性 rank 升序 → 原来的 {@code published_at DESC, id DESC}。
     * 没搜关键词时直接返回原排序键，行为逐字不变。
     *
     * <p>注意 {@code selectAggRows} 只取 7 个轻列、没有 description：
     * 这不影响判定 —— WHERE 保证命中行至少命中一个字段，title/company 都没命中
     * 的那批必然是 description 命中，{@code rankOf} 会正确落到 low(2)。
     */
    private static Comparator<JobListAggregator.Group> t201GroupOrder(JobQueryRequest request) {
        String keyword = request.getKeyword();
        if (keyword == null || keyword.isBlank()) {
            return JobListAggregator.byPublishedOrder();
        }
        return Comparator
                .comparingInt((JobListAggregator.Group g) -> RelevanceMatcher.rankOf(
                        g.representative().getTitle(),
                        g.representative().getCompanyName(),
                        g.representative().getDescription(), keyword))
                .thenComparing(JobListAggregator.byPublishedOrder());
    }

    /**
     * 给当前页 records 填 {@code matchScope / relevance / filteredReason}，
     * 算行口径统计，并回显本次生效的三个参数。
     *
     * <p><b>这里没有任何删记录的分支</b>：filteredReason 只是标记；
     * includeFiltered=false 时连字段都不填，但岗位照常返回。
     * 统计与列表共用同一个 {@code jobMatchConditions}，不会口径漂移。
     */
    private void decorateT201(JobListPageVO result, JobQueryRequest request) {
        String scope = t201Scope(request);
        boolean onlyTitle = Boolean.TRUE.equals(request.getOnlyTitleMatch());
        boolean include = Boolean.TRUE.equals(request.getIncludeFiltered());
        String keyword = blankToNull(request.getKeyword());

        result.setKeywordScope(scope);
        result.setOnlyTitleMatch(onlyTitle);
        result.setIncludeFiltered(include);

        // 没搜关键词：不判定、不统计，列表行为与改造前逐字一致（验收 4 的兜底）。
        if (keyword == null) {
            return;
        }

        // ---- 行口径统计（titleHitCount / contentOnlyCount） ----
        try {
            boolean pushdown = resolveCredibilityPushdown(request);
            String credLevelForSql = pushdown ? blankToNull(request.getCredibilityLevel()) : null;
            Map<String, Object> counts = jobMapper.countRelevanceBreakdown(
                    keyword,
                    request.getCity(),
                    ProvinceCityCatalog.districtPrefix(request.getDistrict()),
                    request.getExperience(),
                    request.getSalary(),
                    request.getEducation(),
                    request.getIndustry(),
                    request.getCompanyScale(),
                    request.getSource(),
                    credLevelForSql, pushdown,
                    salaryNumericFilterEnabled, salaryOverlapFilterEnabled,
                    provinceCitiesOf(request), request.getPublishedWithinDays(),
                    scope, onlyTitle);
            long allRows = t201AsLong(counts == null ? null : counts.get("allRows"));
            long titleHits = t201AsLong(counts == null ? null : counts.get("titleHits"));
            result.setTitleHitCount(titleHits);
            result.setContentOnlyCount(Math.max(0, allRows - titleHits));
        } catch (Exception e) {
            // 可选配置表 / 统计 SQL 出问题都不能把列表接口带挂。
            log.warn("[T201] 相关性统计失败，按 0 处理（列表不受影响）：{}", e.getMessage());
        }

        // ---- 当前页逐条判定 ----
        List<TitleFilterRule> rules = include ? loadFlagRules() : List.of();
        if (result.getRecords() == null) {
            return;
        }
        for (JobListItemVO vo : result.getRecords()) {
            RelevanceMatcher.Match m = RelevanceMatcher.judge(
                    vo.getTitle(), vo.getCompanyName(), vo.getDescription(), keyword);
            vo.setMatchScope(m.matchScope());
            vo.setRelevance(m.relevance());
            if (include) {
                vo.setFilteredReason(TitleFlagMatcher.reasonIfFlagged(vo.getTitle(), rules));
            }
        }
    }

    /** 读取「启用 + flag」规则；表未建时降级成无规则，绝不让列表 500。 */
    private List<TitleFilterRule> loadFlagRules() {
        try {
            List<TitleFilterRule> rules = titleFilterRuleMapper.listEnabledFlagRules();
            return rules == null ? List.of() : rules;
        } catch (Exception e) {
            log.warn("[T201] 读取标题标记规则失败，按无规则处理：{}", e.getMessage());
            return List.of();
        }
    }

    /** 名字带 t201 前缀：类里已有一个 {@code asLong(Object)}，避免重名。 */
    private static long t201AsLong(Object v) {
        if (v instanceof Number) {
            return ((Number) v).longValue();
        }
        if (v == null) {
            return 0L;
        }
        try {
            return Long.parseLong(v.toString());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    // ==================== T117：展示层聚合（dedupe=true） ====================

    /**
     * 聚合分页。
     *
     * <h3>为什么分页必须在聚合之后</h3>
     * 如果先按 20 行分页、再在页内合并，同一组会跨页出现两次（第 1 页 3 条、第 2 页 2 条），
     * 用户翻页时会看到"刚看过的岗位又出现一遍" —— 那正是本单要治的病。
     * 所以顺序固定为：取全量候选 → 聚合 → 按卡片切页 → 只把那 20 张卡的代表行查成完整行。
     *
     * <h3>两条取数路径</h3>
     * <ul>
     *   <li><b>没有计算型筛选</b>（绝大多数请求）：只取 7 个轻列（{@code selectAggRows}），
     *       聚合完只对当前页 20 条取完整列并 decorate —— 比改前"全量 decorate"更省；</li>
     *   <li><b>挂了 employerType / credibilityLevel 筛选</b>：这两个值 SQL 算不出来，
     *       必须先 decorate 才能过滤。此时沿用原来的全量取数，只是把结果留在内存里聚合，
     *       不再走 {@code manualPage}（否则等于在未聚合的数据上切页）。</li>
     * </ul>
     */
    private JobListPageVO searchJobsDeduped(JobQueryRequest request, int pageNo, int size) {
        long t0 = System.currentTimeMillis();

        String employerTypeParam = blankToNull(request.getEmployerType());
        String credibilityParam = blankToNull(request.getCredibilityLevel());
        // T146 任务1：只带 credibilityLevel、且开关开启、且没带 employerType 时，
        // 把等级下推到 SQL（走 idx_job_cred_level 索引），不再全量取回在内存里过滤。
        boolean pushdownCredibility = resolveCredibilityPushdown(request);
        // 内存计算型筛选：带 employerType，或带 credibilityLevel 但下推被关/不可用。
        boolean needComputedFilter = employerTypeParam != null
                || (credibilityParam != null && !pushdownCredibility);
        // T191：district 前缀改用带「去区/县后缀容错」的版本（内部仍先走 T73 §B 别名归并）。
        String districtParam = ProvinceCityCatalog.districtPrefix(request.getDistrict());
        List<String> provinceCities = provinceCitiesOf(request);
        Integer publishedWithinDays = request.getPublishedWithinDays();

        // 下推时传给 SQL 的等级；非下推时传 null（对应 filterByCredibilityLevel=false）。
        String credLevelForSql = pushdownCredibility ? credibilityParam : null;

        // ---- 1. 取候选行 ----
        long tFetch0 = System.currentTimeMillis();
        List<Job> candidates;
        if (needComputedFilter) {
            // 计算型筛选：必须拿完整列才能 decorate + 过滤（不下推 credibility）
            candidates = jobMapper.selectAllMatching(
                    request.getKeyword(), request.getCity(), districtParam,
                    request.getExperience(), request.getSalary(), request.getEducation(), request.getIndustry(),
                    request.getCompanyScale(), request.getSource(), null, false, salaryNumericFilterEnabled, salaryOverlapFilterEnabled,
                    provinceCities, publishedWithinDays, t201Scope(request), t201OnlyTitle(request));
        } else {
            // 常用路径：只取聚合需要的 7 列；下推开启时带上 credibility_level 过滤，
            // 关闭时 credLevelForSql=null、filterByCredibilityLevel=false，与改前逐字一致。
            candidates = jobMapper.selectAggRows(
                    request.getKeyword(), request.getCity(), districtParam,
                    request.getExperience(), request.getSalary(), request.getEducation(), request.getIndustry(),
                    request.getCompanyScale(), request.getSource(), credLevelForSql, pushdownCredibility,
                    salaryNumericFilterEnabled, salaryOverlapFilterEnabled,
                    provinceCities, publishedWithinDays, t201Scope(request), t201OnlyTitle(request));
        }
        long tFetch = System.currentTimeMillis() - tFetch0;

        // ---- 2. 计算型筛选（在聚合之前做：先筛掉不要的，再合并剩下的） ----
        long tDec0 = System.currentTimeMillis();
        List<Job> filtered = candidates;
        if (needComputedFilter) {
            decorate(candidates, buildContext());
            String targetType = EmployerTypeConstants.fromLabel(employerTypeParam);
            filtered = new ArrayList<>();
            for (Job job : candidates) {
                if (employerTypeParam != null && !targetType.equals(job.getEmployerType())) {
                    continue;
                }
                if (credibilityParam != null && !credibilityParam.equalsIgnoreCase(job.getCredibilityLevel())) {
                    continue;
                }
                filtered.add(job);
            }
        }
        long tDec = System.currentTimeMillis() - tDec0;

        // ---- 3. 聚合 + 分页 ----
        long tAgg0 = System.currentTimeMillis();
        // T201：搜了关键词就按「相关性 → 发布时间」排组，与 dedupe=false 的 SQL 排序同口径。
        // 没搜关键词时 t201GroupOrder 返回原来的 BY_PUBLISHED，逐字不变。
        List<JobListAggregator.Group> groups = JobListAggregator.group(filtered, t201GroupOrder(request));
        long total = groups.size();          // 卡片数（分页总量）
        long rawTotal = filtered.size();     // 聚合前行数
        long from = (long) (pageNo - 1) * size;
        List<JobListAggregator.Group> pageGroups;
        if (from >= groups.size()) {
            pageGroups = List.of();
        } else {
            pageGroups = groups.subList((int) from, (int) Math.min(groups.size(), from + size));
        }
        long tAgg = System.currentTimeMillis() - tAgg0;

        if (pageGroups.isEmpty()) {
            log.info("[LIST-TIMING] dedupe size={} total={} rawTotal={} fetch={}ms decorate={}ms agg={}ms subtotal={}ms",
                    size, total, rawTotal, tFetch, tDec, tAgg,
                    System.currentTimeMillis() - t0);
            return JobListPageVO.of(List.of(), total, rawTotal, pageNo, size, true);
        }

        // ---- 4. 把当前页的代表行补成完整列表行 ----
        long tDetail0 = System.currentTimeMillis();
        List<Long> ids = new ArrayList<>(pageGroups.size());
        for (JobListAggregator.Group g : pageGroups) {
            ids.add(g.representative().getId());
        }
        Map<Long, Job> byId = new HashMap<>();
        if (needComputedFilter) {
            // 上面已经 decorate 过，直接复用 —— 再查一次纯属浪费
            for (Job job : candidates) {
                byId.put(job.getId(), job);
            }
        } else {
            List<Job> full = jobMapper.selectListByIds(ids);
            // 必须 decorate 之后再取：计算字段（employerType / credibility / freshness）
            // 是 decorate 填在 Job 上的，轻行里没有
            decorate(full, buildContext());
            for (Job job : full) {
                byId.put(job.getId(), job);
            }
        }
        long tDetail = System.currentTimeMillis() - tDetail0;

        // ---- 5. 按聚合顺序转 VO ----
        List<JobListItemVO> records = new ArrayList<>(pageGroups.size());
        for (JobListAggregator.Group g : pageGroups) {
            Job job = byId.get(g.representative().getId());
            // 聚合完成到取详情之间岗位可能被下架（selectListByIds 带 status=1）——
            // 跳过它，别把已下架的岗位显示出来。这一页少一条是可以接受的。
            if (job == null) {
                continue;
            }
            JobListItemVO vo = toListItem(job);
            vo.setGroupCount(g.groupCount());
            vo.setOtherCities(g.otherCities());
            vo.setOtherCityCount(g.otherCityCount());
            vo.setDuplicates(toDuplicates(g.sameCityOthers()));
            records.add(vo);
        }

        long elapsed = System.currentTimeMillis() - t0;
        log.info("[LIST-TIMING] dedupe size={} cards={} total={} rawTotal={} fetch={}ms decorate={}ms agg={}ms detail={}ms subtotal={}ms",
                size, records.size(), total, rawTotal, tFetch, tDec, tAgg, tDetail, elapsed);
        return JobListPageVO.of(records, total, rawTotal, pageNo, size, true);
    }

    /** 同城其它行 → 展开区用的轻量 VO。 */
    private List<JobDuplicateVO> toDuplicates(List<Job> others) {
        if (others == null || others.isEmpty()) {
            return List.of();
        }
        List<JobDuplicateVO> out = new ArrayList<>(others.size());
        for (Job job : others) {
            JobDuplicateVO vo = new JobDuplicateVO();
            vo.setId(job.getId());
            vo.setSource(job.getSource());
            vo.setSourceUrl(job.getSourceUrl());
            vo.setCity(job.getCity());
            vo.setSalaryRange(job.getSalaryRange());
            vo.setPublishedAt(job.getPublishedAt());
            out.add(vo);
        }
        return out;
    }

    // ==================== T117 之前的老路径（dedupe=false 时原样使用） ====================

    /** T117 之前的完整实现，<b>逻辑一行未改</b>，只是抽成方法并接收已算好的 pageNo/size。 */
    private IPage<JobListItemVO> searchJobsLegacy(JobQueryRequest request, int pageNo, int size) {
        String employerTypeParam = blankToNull(request.getEmployerType());
        String credibilityParam = blankToNull(request.getCredibilityLevel());
        // T146 任务1：只带 credibilityLevel 且开关开启、且没带 employerType 时，下推到 SQL。
        boolean pushdownCredibility = resolveCredibilityPushdown(request);
        boolean needComputedFilter = employerTypeParam != null
                || (credibilityParam != null && !pushdownCredibility);
        // 下推时传给 SQL 的等级；非下推时 null（filterByCredibilityLevel=false）。
        String credLevelForSql = pushdownCredibility ? credibilityParam : null;

        // T73 §B：二级地区先归一到"匹配键"再进 SQL。
        // 前端回传的是**规范名**（广州番禺区），而库里同时存在 `广州番禺` 与 `广州番禺区`
        // 两种原值 —— 直接拿规范名做前缀 `LIKE '广州番禺区%'` 会漏掉短名那一条。
        // CityCatalog.districtPrefix 把规范名换回短名（广州番禺），一条 LIKE 覆盖两种写法。
        // 未登记的地区原样返回，所以这条转换对非归并地区是**完全无行为变化**的。
        //
        // T191 改成 ProvinceCityCatalog.districtPrefix：内部先跑上面这段 T73 归并，
        // 再叠一层「去掉 区/县 后缀也能匹配」的容错（广州天河区 → 广州天河）。
        // 去掉后若退化成纯城市名会保留原值，避免「长沙县」把整个长沙捞进来。
        String districtParam = ProvinceCityCatalog.districtPrefix(request.getDistrict());
        List<String> provinceCities = provinceCitiesOf(request);
        Integer publishedWithinDays = request.getPublishedWithinDays();

        // 关键分支：**不传 T19 新参数时，走的还是 T17 那条原封不动的分页 SQL**。
        // 这不是偷懒 —— 需求书铁律要求"不传 employerType 时行为与现在完全一致"，
        // 让旧路径完全不经过新代码，是满足这条要求最可靠的办法。
        if (!needComputedFilter) {
            long t0 = System.currentTimeMillis();

            // T95 任务2：把 COUNT(*) 与主查询拆开计时（MP 默认把两者绑在一次 searchJobs 里）。
            // 自己算 count，再关掉分页插件的自动 count，只取数据，段与段互不干扰。
            long tCount0 = System.currentTimeMillis();
            long total = jobMapper.countSearchJobs(
                    request.getKeyword(),
                    request.getCity(),
                    districtParam,
                    request.getExperience(),
                    request.getSalary(),
                    request.getEducation(),
                    request.getIndustry(),
                    request.getCompanyScale(),
                    request.getSource(),
                    credLevelForSql, pushdownCredibility, salaryNumericFilterEnabled, salaryOverlapFilterEnabled,
                    provinceCities, publishedWithinDays,
                    t201Scope(request), t201OnlyTitle(request)
            );
            long tCount = System.currentTimeMillis() - tCount0;

            long tMain0 = System.currentTimeMillis();
            Page<Job> page = new Page<>(pageNo, size);
            page.setSearchCount(false);   // 自己已算过 count，别让 MP 再发一次
            page.setTotal(total);
            IPage<Job> result = jobMapper.searchJobs(
                    page,
                    request.getKeyword(),
                    request.getCity(),
                    districtParam,
                    request.getExperience(),
                    request.getSalary(),
                    request.getEducation(),
                    request.getIndustry(),
                    request.getCompanyScale(),
                    request.getSource(),
                    credLevelForSql, pushdownCredibility, salaryNumericFilterEnabled, salaryOverlapFilterEnabled,
                    provinceCities, publishedWithinDays,
                    t201Scope(request), t201OnlyTitle(request)
            );
            long tMain = System.currentTimeMillis() - tMain0;

            // T95：buildContext() 现在走 buildContextForRead()（按 poolVersion 缓存，
            // 免去每请求 3 条 SQL 的固定开销），这正是 size=20 慢的主因之一。
            long tDec0 = System.currentTimeMillis();
            decorate(result.getRecords(), buildContext());
            long tDec = System.currentTimeMillis() - tDec0;
            long tConv0 = System.currentTimeMillis();
            IPage<JobListItemVO> voPage = toListItemPage(result);
            long tConv = System.currentTimeMillis() - tConv0;
            long tTotal = System.currentTimeMillis() - t0;
            // 序列化（Jackson 把 voPage 写成 JSON）发生在 Controller 返回之后，本方法夹不到；
            // 它 ≈ curl 实测总耗时 − 下面 controller 段的 service 耗时，由 DSH 实测相减得到。
            log.info("[LIST-TIMING] default size={} total={} count={}ms main={}ms decorate={}ms convert={}ms subtotal={}ms",
                    size, total, tCount, tMain, tDec, tConv, (tCount + tMain + tDec + tConv));
            return voPage;
        }

        // 新参数路径：employerType / credibilityLevel 都是算出来的，SQL 无法 WHERE，
        // 只能取回全量在内存里算完再过滤再切页（当前 249 行，开销可忽略）。
        // 筛选条件与 searchJobs 共用同一个 <sql> 片段，口径不会漂。
        long t0 = System.currentTimeMillis();
        List<Job> all = jobMapper.selectAllMatching(
                request.getKeyword(),
                request.getCity(),
                districtParam,
                request.getExperience(),
                request.getSalary(),
                request.getEducation(),
                request.getIndustry(),
                request.getCompanyScale(),
                request.getSource(),
                null, false, salaryNumericFilterEnabled, salaryOverlapFilterEnabled,
                provinceCities, publishedWithinDays,
                t201Scope(request), t201OnlyTitle(request)
        );
        long tSql = System.currentTimeMillis() - t0;
        long tDec0 = System.currentTimeMillis();
        decorate(all, buildContext());
        long tDec = System.currentTimeMillis() - tDec0;

        String targetType = EmployerTypeConstants.fromLabel(employerTypeParam);
        List<Job> filtered = new ArrayList<>();
        for (Job job : all) {
            if (employerTypeParam != null && !targetType.equals(job.getEmployerType())) {
                continue;
            }
            if (credibilityParam != null && !credibilityParam.equalsIgnoreCase(job.getCredibilityLevel())) {
                continue;
            }
            filtered.add(job);
        }
        long tConv0 = System.currentTimeMillis();
        IPage<JobListItemVO> voPage = toListItemPage(manualPage(filtered, pageNo, size));
        long tConv = System.currentTimeMillis() - tConv0;
        long tTotal = System.currentTimeMillis() - t0;
        log.info("[LIST-TIMING] filtered size={} matched={} sql={}ms decorate={}ms convert={}ms total={}ms",
                size, all.size(), tSql, tDec, tConv, tTotal);
        return voPage;
    }

    // ==================== T91：求职端列表瘦身 ====================

    /**
     * {@code IPage<Job>} → {@code IPage<JobListItemVO>}，保留分页元数据（total/size/current）。
     *
     * <p>转换必须放在 <b>decorate 之后</b>：计算字段（employerType / credibility /
     * freshness）是 decorate 填在 Job 上的，先转再装饰 VO 里就永远是 null。
     */
    private IPage<JobListItemVO> toListItemPage(IPage<Job> page) {
        Page<JobListItemVO> out = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        List<JobListItemVO> records = new ArrayList<>(page.getRecords().size());
        for (Job job : page.getRecords()) {
            records.add(toListItem(job));
        }
        out.setRecords(records);
        return out;
    }

    /** 单条 Job → 列表 VO。rawText 在这一步被丢弃 —— 这是 T91 瘦身的核心。 */
    private JobListItemVO toListItem(Job job) {
        JobListItemVO vo = new JobListItemVO();
        vo.setId(job.getId());
        vo.setSource(job.getSource());
        vo.setSourceUrl(job.getSourceUrl());
        vo.setTitle(job.getTitle());
        vo.setCompanyName(job.getCompanyName());
        vo.setCity(job.getCity());
        vo.setSalaryRange(job.getSalaryRange());
        vo.setExperienceRequired(job.getExperienceRequired());
        vo.setEducationRequired(job.getEducationRequired());
        vo.setIndustry(job.getIndustry());
        vo.setCompanyScale(job.getCompanyScale());
        vo.setWelfare(job.getWelfare());
        vo.setDescription(job.getDescription());
        vo.setStatus(job.getStatus());
        vo.setPublishedAt(job.getPublishedAt());
        vo.setCreatedAt(job.getCreatedAt());
        vo.setEmployerType(job.getEmployerType());
        vo.setEmployerTypeLabel(job.getEmployerTypeLabel());
        vo.setCredibilityLevel(job.getCredibilityLevel());
        vo.setFreshnessDays(job.getFreshnessDays());
        vo.setFreshnessLevel(job.getFreshnessLevel());
        return vo;
    }

    /**
     * 给一批岗位补上 T19 的两个计算字段（招聘方身份 + 可信度等级）。
     *
     * <p>描述每条岗位只解析一次，身份与可信度共用 —— 解析器是纯字符串操作，
     * 重复解析等于把同一段文本切两遍。
     */
    private void decorate(List<Job> jobs, CredibilityContext context) {
        if (jobs == null || jobs.isEmpty()) {
            return;
        }
        // T29：本页涉及的公司名一次批量读核验缓存（1 条 SQL、0 次外部调用）。
        // 必须放在循环外：放进循环就是「一页 20 条岗位 = 20 条 SQL」。
        //
        // 这一步是「列表页等级」与「详情页等级」一致的关键。核验信号如果只接进
        // credibilityReport()，同一个岗位会出现列表 L1、点进去 L3 的矛盾 ——
        // 而两条路共用 buildContext() 本来就是为了保证一致（见 getJobDetail 的注释）。
        Map<String, CompanyVerification> verifications = loadVerificationMap(jobs);
        for (Job job : jobs) {
            JobDescriptionParser.ParsedDescription parsed =
                    JobDescriptionParser.parse(job.getDescription());
            EmployerTypeResult employerType = EmployerTypeClassifier.classify(
                    job.getTitle(), job.getCompanyName(), job.getIndustry(),
                    job.getDescription(), parsed);

            // T92：身份标签仍然每条现算 —— 它是纯文本规则（不看别的岗位、不看核验），
            // 成本低且完全确定，没必要落库。
            job.setEmployerType(employerType.getType());
            job.setEmployerTypeLabel(employerType.getLabel());

            // 可信度：库里算好的就用，没算过/核验后过期才现算（现算完顺手写回）。
            // 命中库值时 credibilityScore 不会被设置 —— 它只在现算路径产生，
            // 而 Job 上的这个分数没有任何消费方（详情与报告各自现算，
            // 见 getJobDetail / credibilityReport），所以这里留空是安全的。
            //
            // T94：列表 VO 只消费 credibilityLevel、完全不读 signals，而 jobListColumns
            // 故意不 SELECT credibility_signals（省 1~2KB/行）。所以这里传 needSignals=false：
            // 只要 credibility_level + credibility_computed_at 在（T92 已全量回填），
            // 就直接命中缓存、零重算、零回写。详情/统计路径需要 signals，仍走默认 true。
            credibilityPersistence.fillFromCacheOrCompute(
                    job, context, verifications.get(job.getCompanyName()), false);
        }
        // 新鲜度放循环外单独走一遍：它不依赖上面算出的任何东西，
        // 抽出来之后管理端列表也能复用（见 applyFreshness）。
        applyFreshness(jobs);
    }

    /**
     * T29：按一批岗位涉及的公司名批量读核验缓存。
     *
     * <p><b>只读缓存，不触发任何外部调用</b> —— 打开列表页/统计页不能消耗额度，
     * 这是 T29 的铁律之一（见 {@code CompanyVerifyService#loadCachedBatch}）。
     *
     * <p>返回的 map 以岗位上的原始公司名为键，取不到时返回 {@code UNCHECKED}，
     * 评估器对 UNCHECKED 不产生任何信号。
     */
    private Map<String, CompanyVerification> loadVerificationMap(List<Job> jobs) {
        if (jobs == null || jobs.isEmpty()) {
            return Map.of();
        }
        List<String> names = new ArrayList<>(jobs.size());
        for (Job job : jobs) {
            names.add(job.getCompanyName());
        }
        return companyVerifyService.loadCachedBatch(names);
    }

    /**
     * T23/P0：只补新鲜度两个计算字段。
     *
     * <p>为什么要从 {@link #decorate} 里拆出来：管理端列表（{@code /api/job/admin/list}）
     * 走的是另一条查询路径，它不需要身份与可信度，但需要新鲜度
     * （"哪些行太久没刷"是管理端的核心诉求）。它比 decorate 轻得多 ——
     * 不查 CredibilityContext 那 3 条 SQL，只做一次时间差计算。
     *
     * <p><b>T43：口径是采集时间 {@code createdAt}，不是 {@code updatedAt}。</b>
     * 后者是"行最后被写入的时间"，S6 回填只改了两个字段就把 159 行刷成当天，
     * 直接导致面板上 43 条陈旧数据消失（详见 FreshnessUtils 类注释）。
     */
    private void applyFreshness(List<Job> jobs) {
        if (jobs == null || jobs.isEmpty()) {
            return;
        }
        // now 取一次：同一批岗位用同一个"现在"，避免请求跨天时前后半批差一天。
        LocalDateTime now = LocalDateTime.now();
        for (Job job : jobs) {
            Integer days = FreshnessUtils.daysSinceCollected(job.getCreatedAt(), now);
            job.setFreshnessDays(days);
            job.setFreshnessLevel(FreshnessUtils.levelOf(days));
        }
    }

    /**
     * 一次性取回可信度需要的跨表数据。
     *
     * <p>列表页与详情页都用它 —— 必须一致，否则会出现"列表显示 L3、点进去显示 L4"
     * 这种最伤信任的不一致。全量查的代价（3 条 SQL）远小于不一致的代价。
     */
    /**
     * 跨岗位数据上下文。
     *
     * <p>T92：实现搬到 {@link CredibilityPersistenceService#buildContext()}，
     * 这里只做委托 —— 入库时算与列表时算必须用同一份构建逻辑，
     * 两处各写一遍迟早漂移（表现为"新采进来的岗位和老岗位等级对不上"）。
     */
    // T95 任务2：读路径走 buildContextForRead()（按 poolVersion 缓存 buildContext，
    // 砍掉每请求 3 条 SQL 的固定开销，这正是 size=20 这种小页慢的主因之一）。
    // 写入/回填路径仍用 credibilityPersistence.buildContext() 实时构建，保证 ingest 时结论正确。
    private CredibilityContext buildContext() {
        return credibilityPersistence.buildContextForRead();
    }

    /** 手工切页：内存过滤后的结果没有分页插件可用，只能自己切。 */
    private IPage<Job> manualPage(List<Job> all, int pageNo, int size) {
        int total = all.size();
        int from = Math.min((pageNo - 1) * size, total);
        int to = Math.min(from + size, total);
        Page<Job> page = new Page<>(pageNo, size);
        page.setTotal(total);
        page.setRecords(new ArrayList<>(all.subList(from, to)));
        return page;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    /**
     * T146 任务1：是否把 credibilityLevel 下推到 SQL。
     *
     * <p>条件（三者同时满足）：
     * <ol>
     *   <li>开关 {@code job.list.credibility-pushdown.enabled} 开启；</li>
     *   <li>只传了 credibilityLevel（{@code employerType} 为空）—— employerType 没有列，永远内存算；</li>
     *   <li>两者都传时保持内存分支（且同样只取必要列）。</li>
     * </ol>
     * 抽成方法是为了让「下推决策」可被单元测试直接断言，也避免两条列表路径各写一遍漂移。
     */
    boolean resolveCredibilityPushdown(JobQueryRequest request) {
        String credibilityParam = blankToNull(request.getCredibilityLevel());
        String employerTypeParam = blankToNull(request.getEmployerType());
        return credibilityPushdownEnabled && credibilityParam != null && employerTypeParam == null;
    }

    // ==================== T146 任务2：列表缓存辅助 ====================

    /**
     * 读取岗位池版本号；Redis 不可用（取不到 / 返回 "unavailable" sentinel）时返回 null。
     * null 表示无法靠 poolVersion 做失效，此时 {@link #searchJobs} 直接不缓存、退化为实时。
     */
    private String safePoolVersion() {
        try {
            String v = jobCache.poolVersion();
            return (v == null || "unavailable".equals(v)) ? null : v;
        } catch (Exception e) {
            return null;
        }
    }

    /** 列表缓存累计命中率（百分比，整数）。 */
    private int listCacheHitRate() {
        long hits = listCacheHits.get();
        long total = hits + listCacheMisses.get();
        return total == 0 ? 0 : (int) (hits * 100 / total);
    }

    @Override
    public JobDetailResponse getJobDetail(Long jobId, boolean adminPreview) {
        Job job = jobMapper.selectById(jobId);
        if (job == null) {
            // T171：本类 9 处"职位不存在"全部从裸 RuntimeException 换成带码抛出。
            // code 仍是 800（不变），但 HTTP 由 500 变成 404 —— 前端读的是 code，不受影响；
            // 监控侧则能分辨"用户点了一个早被下架的岗位"和"job-service 真挂了"。
            // Feign 调用方（/internal/** 与带 X-SR-Feign-Call 的调用）仍是 200+800。
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }

        // T78 §0-2（R4-1）：未上线（status≠1）的岗位只对管理员开放。
        //
        // 抛的是**与"岗位不存在"完全相同**的那个异常：前端与任何登录用户看到的都是
        // 同一句「职位不存在」。这不是偷懒，而是刻意的 —— 一旦非管理员拿到"存在但未审"
        // 的差别（无论靠返回码、文案还是耗时），job.id 自增可枚举就意味着
        // **可以一条条探出所有待审投稿**。
        //
        // status 为 null 也一并挡掉：job.status 是 NOT NULL DEFAULT 1，
        // 出现 null 只可能来自"DDL 变更 / 手工插入"这类异常数据，
        // 那种数据同样不该走公开读路径。
        //
        // T102 补一个例外：**已下架**（offline_reason 非空）的岗位对所有人可见，
        // 但带着 status=0 返回，让前端显示「该岗位已下架（原因 · 时间）」。
        // 理由：这类岗位本来就公开过（用户可能从收藏、历史记录、外部链接点进来），
        // 告诉他"下架了"比"岗位不存在"有用得多，也不会泄露任何未公开信息。
        // 而"用户投稿待审"（status=0 但 reason 为空）仍然返回"岗位不存在"，
        // T78 的防枚举口径一个字没变。
        boolean offlineVisible = !Integer.valueOf(1).equals(job.getStatus())
                && job.getOfflineReason() != null && !job.getOfflineReason().isBlank();
        if (!adminPreview && !offlineVisible && !Integer.valueOf(1).equals(job.getStatus())) {
            log.warn("拒绝非管理员读取未上线岗位：jobId={}, status={}", jobId, job.getStatus());
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }

        List<Long> skillIds = jobSkillMapper.selectSkillIdsByJobId(jobId);
        List<String> skills = skillIds.isEmpty() 
                ? Collections.emptyList() 
                : skillTagMapper.selectTagNamesByIds(skillIds);

        JobDetailResponse response = new JobDetailResponse();
        response.setId(job.getId());
        response.setSource(job.getSource());
        response.setSourceUrl(job.getSourceUrl());
        response.setTitle(job.getTitle());
        response.setCompanyName(job.getCompanyName());
        response.setCity(job.getCity());
        response.setSalaryRange(job.getSalaryRange());
        response.setExperienceRequired(job.getExperienceRequired());
        response.setEducationRequired(job.getEducationRequired());
        // 透传两个"列已建、数据待重采"的字段（现在恒为 null，理由见 Job 实体的注释）
        response.setIndustry(job.getIndustry());
        response.setCompanyScale(job.getCompanyScale());
        response.setWelfare(job.getWelfare());
        response.setDescription(job.getDescription());
        // T103：JD 正文单独一列，详情页"职位描述"读这个。
        // description 仍然透传（老前端 / 排障要看标签串），但**不是**给人看的正文。
        response.setJdText(job.getJdText());
        response.setJdSource(job.getJdSource());
        response.setPublishedAt(job.getPublishedAt());
        response.setSkills(skills);

        // T102：把下架状态一起带出去 —— 前端靠它决定显示"已下架（原因·时间）"
        // 还是正常岗位详情。在招时 status=1、两个 offline 字段为 null。
        response.setStatus(job.getStatus());
        response.setOfflineReason(job.getOfflineReason());
        response.setOfflineAt(job.getOfflineAt());

        // T19：招聘方身份 + 岗位可信度。
        // 用与列表页相同的 buildContext()，保证"列表页看到的等级"与"点进去看到的"一致。
        //
        // T29：这里必须和 decorate() 一样带上核验结论，否则这条不变量就被打破了 ——
        // 列表页（decorate）带上、详情页不带，同一个岗位会出现两个等级。
        JobDescriptionParser.ParsedDescription parsed = JobDescriptionParser.parse(job.getDescription());
        EmployerTypeResult employerType = EmployerTypeClassifier.classify(
                job.getTitle(), job.getCompanyName(), job.getIndustry(), job.getDescription(), parsed);
        CredibilityResult credibility = CredibilityEvaluator.evaluate(
                job, employerType, parsed, buildContext(),
                companyVerifyService.loadCached(job.getCompanyName()));

        response.setEmployerType(employerType.getType());
        response.setEmployerTypeLabel(employerType.getLabel());
        response.setEmployerEvidence(employerType.getEvidenceList());
        response.setRecruiterTitle(employerType.getRecruiterTitle());
        response.setFinancingStage(employerType.getFinancingStage());
        response.setCredibilityLevel(credibility.getLevel());
        response.setCredibilityLabel(credibility.getLevelLabel());
        response.setCredibilityScore(credibility.getScore());
        response.setCredibilitySignals(credibility.getSignals());
        response.setHardGateApplied(credibility.isHardGateApplied());
        response.setHardGateReason(credibility.getHardGateReason());

        // T23/P0：三个时间各归各位。
        // publishedAt 已在上面 set 过 —— 那是"平台发布于"，与下面的采集时间不是一回事。
        // T43：freshnessDays/Level 走采集时间 createdAt（updatedAt 会被非数据写入污染，
        // 它仍然照常透传出去给页面显示，但不再参与"多旧"的计算）。
        response.setCreatedAt(job.getCreatedAt());
        response.setUpdatedAt(job.getUpdatedAt());
        Integer days = FreshnessUtils.daysSinceCollected(job.getCreatedAt(), LocalDateTime.now());
        response.setFreshnessDays(days);
        response.setFreshnessLevel(FreshnessUtils.levelOf(days));
        response.setFreshnessLabel(FreshnessUtils.labelOf(FreshnessUtils.levelOf(days)));

        return response;
    }

    @Override
    public FilterOptionsResponse filterOptions() {
        // T92：筛选项是字典类数据（行业/城市/经验/学历/规模），只在岗位入库后才可能变，
        // 而每次进入列表页都要拉一遍（实测 145ms）。缓存 30min，入库时失效。
        FilterOptionsResponse cached =
                jobCache.get(JobCacheService.K_FILTER_OPTIONS, FilterOptionsResponse.class);
        if (cached != null) {
            return cached;
        }

        FilterOptionsResponse options = new FilterOptionsResponse();
        // 标签顺序（前端 JobList.vue 一致）：行业 → 城市 → 经验 → 学历 → 公司规模
        options.setIndustry(jobMapper.selectIndustries());

        // T72 §3：城市改成**两级**。
        // 一级 = 纯城市（按岗位数倒序，岗位多的城市排前面，口径同行业那一组）；
        // 二级 = 选中某个城市后才在前端展开的下级地区（districtsByCity）。
        // 切分用白名单 CityCatalog，不再用字符个数正则猜边界（老正则实测切坏过
        // 「郑州管城回族区→郑州管」「驻马店驿城区→驻马」「黔东南丹寨县→黔东」）。
        // ⚠️ 本单**不改**这里：city / districtsByCity 是旧字段，必须逐字保持，
        //    老前端（以及任何缓存/书签里的旧调用）照常走两级筛选。
        fillCityOptions(options);

        // T192：新增字段的映射完备性自检。regionCounts 的 key 是 DB 原值，
        // 官方区划表万一漏收录，这里必须打 warn 列清单，不许把那批岗位静默抹掉
        // （计数本身照样返回，不影响页面数字，见 OfficialRegionCatalog 类注释）。
        List<String> unmappedRegions = OfficialRegionCatalog.unmapped(options.getRegionCounts().keySet());
        if (!unmappedRegions.isEmpty()) {
            log.warn("T192 官方区划表未收录 {} 个 city 原值，已按市级兜底计数，请补录区划数据：{}",
                    unmappedRegions.size(), unmappedRegions);
        }

        // T191：追加省级层。34 个省级行政区是内存常量（province-city.json），
        // 不从 DB DISTINCT（表里根本没有 province 列），也不做全表 UPDATE。
        options.setProvinces(ProvinceCityCatalog.provinces());

        // T134：经验改成固定 3 档（不再从 DB distinct 生成 —— 原来铺出 28 个标签，
        // 3-5年 与 3年以上 语义还重叠）。分档规则在 JobMapper.xml 的 jobMatchConditions 里，
        // 与这里的标签必须逐字一致。
        // T136：把「经验不限」加回来（用户提的：不限那 430 条原来无处可筛）。
        // 语义 = 没有硬性年限要求（字面「经验不限」/ 空 / NULL）；「在校/应届」不并入。
        options.setExperience(List.of("经验不限", "在校/应届", "1-3年", "4-8年", "8年以上"));
        // T134：新增薪资 5 档。旧注释说"刻意不返回 salary_range"—— 那是因为原值有 35 种
        // （10-11K / 1-1.5万 / 15-30K·14薪），摆出来是噪声；现在按下限归成 5 档就不是噪声了。
        // 同样是固定枚举，SQL 侧的换算规则见同一处 XML。
        options.setSalary(List.of("5K以下", "5-10K", "10-15K", "15-25K", "25K以上"));
        options.setEducation(distinctColumnValues("education_required"));
        // industry 与 companyScale 这两项目前**必然返回空数组**：
        // job 表这两列是后加的，存量 159 行都是加列之前采的，值为 NULL。
        // 落库链路已通（JobIngestServiceImpl#convertToJob 两行 setIndustry/setCompanyScale），
        // 新采集进来的岗位会带值，滴灌采集跑几轮之后这两项自动就有内容了。
        // 前端对空数组整行不渲染，所以在那之前页面上不会多出空标签栏。
        options.setCompanyScale(jobMapper.selectCompanyScales());
        // T19 的两组是**固定枚举**，不是 DISTINCT 出来的：身份与等级都是算出来的，
        // 库里没有这两列，只能按分类器的输出域给全集。
        options.setEmployerType(EmployerTypeConstants.FILTER_LABELS);
        options.setCredibilityLevel(CredibilityConstants.FILTER_LEVELS);
        // 刻意**不**返回 salary_range：它有 35 个原值（10-11K、10-12K、10-13K·13薪…），
        // 是采集端抓下来的原始字符串，没做区间归并，摆给用户纯粹是噪声。
        // 库里的这列数据没删，将来把薪资归并成「10-15K / 15-20K / 20K 以上」这种
        // 档位之后，再加回筛选维度才是有意义的。
        //
        // T23/P3：source **重新加回**筛选维度。T17 时因为它只有 boss 一个值被去掉，
        // 现在智联接入后它有了实际选择意义。注意：在真实采到智联数据之前，
        // 这个数组仍然只有 ["boss"] 一项 —— 前端对单值数组照常渲染，
        // 不做"只有一个值就隐藏"的特殊处理，否则等智联数据进来会突然多一行。
        options.setSource(distinctColumnValues("source"));
        jobCache.set(JobCacheService.K_FILTER_OPTIONS, options, JobCacheService.TTL_FILTER_OPTIONS);
        return options;
    }

    /**
     * T72 §3：把「城市原值 + 岗位数」聚合两级筛选项。
     *
     * <p>输入是 {@code job.city} 的原值与其岗位数（{@code selectCityValueCounts}），
     * 输出是：
     * <ul>
     *   <li>{@code city} —— 一级纯城市，按**岗位数倒序**（岗位多的排前面，口径同行业那一组）；
     *   <li>{@code districtsByCity} —— 二级下级地区，同样按岗位数倒序。
     * </ul>
     *
     * <p>城市归属判定<b>不在本方法里</b>，交给 {@code CityCatalog.split}（白名单）。
     * 本方法只做聚合与排序 —— 把"什么算城市"和"怎么排序"分开，
     * 将来换排序策略不用碰城市判定逻辑。
     *
     * <h3>二级项存的是 {@code job.city} 的<b>原值</b>，不是切出来的"片段"</h3>
     *
     * <p>例：{@code districtsByCity} 里 {@code "东莞"} 对应的是
     * {@code ["东莞南城街道","东莞大朗镇",…]}、{@code "长沙"} 对应 {@code ["长沙岳麓区","长沙县",…]}。
     *
     * <p>为什么是原值：二级的筛选条件就是"用这一个原值做前缀匹配"
     * （{@code city LIKE '东莞南城街道%'}），直接把原值给前端，前端原样回传即可，
     * 中间不做任何拼接。曾经试过"拼 city + 片段"，在 {@code 长沙县} 上直接翻车
     * （拼成 {@code 长沙长沙县}，一条都查不到）—— 少一个中间量就少一处可能不一致的地方。
     * 前端要把 {@code 东莞南城街道} 显示成 {@code 南城街道} 是**展示**的事，在那里去前缀即可。
     *
     * <p>未命中白名单的原值：仍然按"整串当城市"进一级列表（{@code CityCatalog} 的兜底），
     * 并在这里打一条 warn 提醒补表。<b>绝不丢弃</b>——丢一条就等于那部分岗位从筛选体系里消失。
     */
    private void fillCityOptions(FilterOptionsResponse options) {
        List<Map<String, Object>> rows = jobMapper.selectCityValueCounts();

        // LinkedHashMap 只为让"同岗位数"时的相对顺序稳定可复现（再按名称排一次兜底）
        Map<String, Integer> cityJobCount = new LinkedHashMap<>();
        Map<String, Map<String, Integer>> districtJobCount = new LinkedHashMap<>();
        // T192：原值 → 岗位数，与上面两级选项同一个 SQL、同一个 status=1 口径。
        // 放在 split 之前累加：即使 CityCatalog 认不出这条原值，计数也不丢。
        Map<String, Integer> regionCounts = new LinkedHashMap<>();
        List<String> unmapped = new ArrayList<>();

        for (Map<String, Object> row : rows) {
            if (row == null) {
                continue;
            }
            String raw = asString(row.get("city"));
            if (raw == null) {
                continue;
            }
            int count = asInt(row.get("cnt"));
            regionCounts.merge(raw, count, Integer::sum);

            CityCatalog.Split split = CityCatalog.split(raw);
            if (split == null) {
                continue;
            }
            if (!split.matched()) {
                unmapped.add(raw);
            }
            cityJobCount.merge(split.city(), count, Integer::sum);

            // 二级项 = 原值本身，但**只有细到了下级地区的才收**
            // （raw 就等于城市名时说明这条岗位只到城市粒度，例：库里就存着"东莞"，
            //   它不该在"东莞"的一级下面再列一个"东莞"当二级）。
            if (!raw.equals(split.city())) {
                // T73 §B：同一个地区的两种写法合到一个键上 —— 键取**规范名**
                // （广州番禺 / 广州番禺区 都记到「广州番禺区」名下，岗位数相加）。
                // 未登记的地区 canonicalDistrict 原样返回，等于什么都不做。
                // 与查询侧 CityCatalog.districtPrefix 是一对：这里决定"列表里出现几个标签"，
                // 那里决定"点下去能筛到哪几种原值"。两边必须同时有，缺一个就是本单要修的两种病。
                String canonical = CityCatalog.canonicalDistrict(raw);
                districtJobCount
                        .computeIfAbsent(split.city(), key -> new LinkedHashMap<>())
                        .merge(canonical, count, Integer::sum);
            }
        }

        List<String> cities = new ArrayList<>(cityJobCount.keySet());
        // 岗位数倒序，同数按名称升序（保证两次请求顺序一致，便于比对与复现）
        cities.sort(Comparator
                .comparingInt((String c) -> cityJobCount.get(c)).reversed()
                .thenComparing(Comparator.naturalOrder()));
        options.setCity(cities);

        Map<String, List<String>> districts = new LinkedHashMap<>();
        for (String city : cities) {
            Map<String, Integer> counts = districtJobCount.get(city);
            if (counts == null || counts.isEmpty()) {
                // 该城市在库里只有裸城市名（如只有"东莞"没有"东莞XX镇"）⇒ 不放空列表，
                // 前端据此不渲染二级行，而不是渲染一行空气泡
                continue;
            }
            List<String> list = new ArrayList<>(counts.keySet());
            list.sort(Comparator
                    .comparingInt((String d) -> counts.get(d)).reversed()
                    .thenComparing(Comparator.naturalOrder()));
            districts.put(city, list);
        }
        options.setDistrictsByCity(districts);
        options.setRegionCounts(regionCounts);

        if (!unmapped.isEmpty()) {
            log.warn("CityCatalog 白名单未命中 {} 个 city 原值，已按「整串当城市」兜底展示"
                    + "（岗位不会丢，但粒度没归并）：{} —— 建议补进 CityCatalog.CITIES",
                    unmapped.size(), unmapped);
        }
    }

    private static String asString(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static int asInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return 0;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    /**
     * 取某列在「在招岗位」里的全部去重值，按字典序返回。
     *
     * <p>列名由本类内部以字面量传入，不接受任何外部输入，因此拼进 SELECT
     * 不存在注入风险——MyBatis-Plus 的 {@code select(String...)} 本身也不支持
     * 把列名参数化成占位符。
     *
     * <p>返回纯字符串数组而不是 {label, value} 对象：JobList.vue 是
     * {@code v-for="loc in filterOptions.city"} 后直接把元素当标签文字渲染的。
     */
    private List<String> distinctColumnValues(String column) {
        List<Object> values = jobMapper.selectObjs(new QueryWrapper<Job>()
                .select("DISTINCT " + column)
                .eq("status", 1)
                .isNotNull(column)
                .ne(column, "")
                .orderByAsc(column));

        return values.stream()
                .filter(Objects::nonNull)
                .map(String::valueOf)
                .filter(value -> !value.isBlank())
                .toList();
    }

    @Override
    public IPage<Job> adminList(JobQueryRequest request) {
        Page<Job> page = new Page<>(
                request.getPage() != null ? request.getPage() : 1,
                request.getSize() != null ? request.getSize() : 10
        );

        LambdaQueryWrapper<Job> wrapper = new LambdaQueryWrapper<>();

        String keyword = request.getKeyword();
        if (keyword != null && !keyword.isBlank()) {
            // 必须用 and(...) 把 OR 条件包成一组！
            // 直接 .like(title).or().like(company) 会和后面的 status 条件平级，
            // 拼出 "AND (status=1 AND title LIKE ? OR company LIKE ?)"，
            // 运算优先级导致 status 筛选**完全失效**——公司名命中的已下线职位也会被查出来。
            wrapper.and(w -> w.like(Job::getTitle, keyword)
                    .or().like(Job::getCompanyName, keyword));
        }
        if (request.getStatus() != null) {
            wrapper.eq(Job::getStatus, request.getStatus());
        }
        // T78 ④-3（R4-4）：补上 source 筛选。
        //
        // 为什么必须补：JobQueryRequest.source 这个字段自称"精确匹配 job.source"（T23/P3 加的），
        // 求职端 searchJobs 走 JobMapper.xml 的 <if test="source != null">，是生效的；
        // 而 adminList 是手拼 LambdaQueryWrapper，**从来没有读它** ——
        // 于是管理端传 source=user_submit 会静默返回全部岗位，"只看待审投稿"这个动作
        // 根本不成立（这正是 R4-4 记录的那条）。
        //
        // 口径与 compare 字段保持一致：精确相等、不传时不拼任何条件（既有行为逐字不变）。
        if (request.getSource() != null && !request.getSource().isBlank()) {
            wrapper.eq(Job::getSource, request.getSource().trim());
        }

        // T107：只看"有用户标注"的岗位。
        // 用 inSql 而不是 join：MP 的 LambdaQueryWrapper 不支持 join，而这里只需要
        // "id 出现在标注表里"这一个条件；子查询走 idx_job，1447 行的量级下等价于一次索引查找。
        // 判据不看标注状态（理由见 JobQueryRequest#hasReport 的注释）。
        if (Boolean.TRUE.equals(request.getHasReport())) {
            wrapper.inSql(Job::getId, "SELECT job_id FROM job_offline_report GROUP BY job_id");
        }

        // T107：排序。只认 reportCount 一个值（避免把前端传来的字符串直接拼进 ORDER BY），
        // 其余情况保持原排序 —— 不传 sortBy 时与改前完全一致。
        //
        // 为什么"按标注数排序"不能用 wrapper.orderByDesc 实现：标注数是一个跨表聚合值，
        // job 表里没有这一列。用 last() 拼一段常量 SQL 是这里能做真实（跨页）排序的最小代价；
        // 排序里再兜 created_at / id 两个键，是为了让同标注数的行有稳定顺序，
        // 否则翻页时会出现"第 1 页看到过的行又出现在第 2 页"。
        if ("reportCount".equalsIgnoreCase(request.getSortBy())) {
            wrapper.last("ORDER BY (SELECT COUNT(*) FROM job_offline_report r WHERE r.job_id = job.id) DESC, "
                    + "created_at DESC, id DESC");
        } else {
            wrapper.orderByDesc(Job::getCreatedAt).orderByDesc(Job::getId);
        }

        // T219：先量化再动手 —— profiling 实测默认查询里真正的大头是 COUNT(*)：
        //   1) SELECT COUNT(*) FROM job             1.30~1.36s（连续 9 次稳定，换任何索引都一样）
        //   2) SELECT * ... ORDER BY created_at ... 0.115s（宽行 filesort）
        //   3) 标注数统计                            0.0016s
        // 根因是 innodb_buffer_pool_size=8MB 装不下 28MB 的 job 表，无条件 count 每次读盘；
        // 带 status 条件只走 1MB 覆盖索引，实测 3.9ms。
        // 所以这里只缓存"完全无筛选"这一种 count，不碰 SQL、不改 total 口径（缓存的就是同一条 SQL 的结果）；
        // 带筛选的一律回源 —— 它们本来就快，也不该被缓存 60 秒。
        boolean cacheableCount = isDefaultAdminQuery(request);
        Long cachedCount = cacheableCount
                ? jobCache.get(JobCacheService.K_ADMIN_DEFAULT_COUNT, Long.class) : null;
        if (cachedCount != null) {
            // MP 的 selectPage 只在 searchCount()==true 时才覆写 total；
            // 关掉它、保留我们填进去的缓存值，就省掉那次 1.3s 的全表 count。
            page.setTotal(cachedCount);
            page.setSearchCount(false);
        }
        IPage<Job> result = jobMapper.selectPage(page, wrapper);
        if (cacheableCount && cachedCount == null) {
            jobCache.set(JobCacheService.K_ADMIN_DEFAULT_COUNT,
                    page.getTotal(), JobCacheService.TTL_ADMIN_DEFAULT_COUNT);
        }
        // T23/P0：管理端也要能看出"哪些行太久没刷"。只补新鲜度，不跑身份与可信度 ——
        // 管理端列表不需要那两个，跑它们意味着每次翻页多打 3 条 SQL。
        applyFreshness(result.getRecords());
        // T107：补标注数（一次 group by，与条数无关；不逐行查）
        applyReportCounts(result.getRecords());
        return result;
    }

    /**
     * T219：本次管理端查询是否「完全没有筛选」。
     *
     * <p>只列 {@link #adminList} 真正拼进 WHERE / ORDER BY 的字段。其余 JobQueryRequest
     * 字段（province/city/dedupe/...）管理端从来不读，传了也不会改变 SQL，
     * 因此不必因为它们的存在就放弃 count 缓存。
     *
     * <p>保守原则：任何叫不准的取值（比如 sortBy 传了个不认识的字符串）一律返回 false，
     * 让它走最慢但绝对正确的回源路径。
     */
    private static boolean isDefaultAdminQuery(JobQueryRequest request) {
        return (request.getKeyword() == null || request.getKeyword().isBlank())
                && request.getStatus() == null
                && (request.getSource() == null || request.getSource().isBlank())
                && !Boolean.TRUE.equals(request.getHasReport())
                && (request.getSortBy() == null || request.getSortBy().isBlank());
    }

    /**
     * T107：给管理端当前页的岗位补「被标注次数 / 待核实数」。
     *
     * <p>一次 {@code GROUP BY job_id} 拿全，和 {@code countSkillsByJob} 同一个思路：
     * 逐行查的话，一页 10 条就是 10 次 SQL，翻一页再 10 次。
     *
     * <p>查不到的岗位<b>填 0</b> 而不是留 null —— 前端表格里 null 会显示成空白，
     * 而"0 次标注"和"这个字段没加载"是两件完全不同的事，不能让它们长得一样。
     */
    private void applyReportCounts(List<Job> jobs) {
        if (jobs == null || jobs.isEmpty()) {
            return;
        }
        List<Long> ids = jobs.stream().map(Job::getId).filter(Objects::nonNull).toList();
        if (ids.isEmpty()) {
            return;
        }
        Map<Long, int[]> stats = new HashMap<>();
        for (Map<String, Object> row : jobMapper.countReportsByJobIds(ids)) {
            Object jobId = row.get("jobId");
            if (!(jobId instanceof Number idNum)) {
                continue;
            }
            int total = row.get("cnt") instanceof Number c ? c.intValue() : 0;
            int pending = row.get("pendingCnt") instanceof Number p ? p.intValue() : 0;
            stats.put(idNum.longValue(), new int[]{total, pending});
        }
        for (Job job : jobs) {
            int[] s = stats.get(job.getId());
            job.setReportCount(s == null ? 0 : s[0]);
            job.setPendingReportCount(s == null ? 0 : s[1]);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteJob(Long jobId) {
        Job job = jobMapper.selectById(jobId);
        if (job == null) {
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }

        // job_skill 上没有外键约束，必须在应用层保证不留下孤儿关联行，
        // 否则同一职位重新采集后，旧的 skill 关联会和新的叠在一起。
        jobSkillMapper.delete(new LambdaQueryWrapper<JobSkill>()
                .eq(JobSkill::getJobId, jobId));
        jobMapper.deleteById(jobId);

        log.info("岗位已删除：jobId={}, title={}", jobId, job.getTitle());
    }

    @Override
    public void updateStatus(Long jobId, Integer status, String reason) {
        if (status == null || (status != 0 && status != 1)) {
            throw new IllegalArgumentException("职位状态只能是 0（下线）或 1（上线）");
        }
        Job job = jobMapper.selectById(jobId);
        if (job == null) {
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }

        LocalDateTime now = LocalDateTime.now();
        LambdaUpdateWrapper<Job> update = new LambdaUpdateWrapper<>();
        update.eq(Job::getId, jobId)
                .set(Job::getStatus, status)
                .set(Job::getUpdatedAt, now);

        if (status == 0) {
            // T102：下架必须同时留下"何时、为什么"。
            // 只写 status=0 会造出"已下架但不知道为什么"的行 —— 那种行运营没法判断
            // 要不要恢复，只能去翻日志，等于把闭环断在最后一步。
            update.set(Job::getOfflineAt, now)
                    .set(Job::getOfflineReason, normalizeOfflineReason(reason));
        } else {
            // 恢复：清空下架痕迹，并把 miss_count 归零。
            // 归零是关键 —— 否则一条因为"连 3 次 404"下架的岗位，恢复后再遇到
            // 一次 404 就立刻凑满阈值又被下架，用户看到的就是"点了恢复没反应"。
            update.set(Job::getOfflineAt, null)
                    .set(Job::getOfflineReason, null)
                    .set(Job::getMissCount, 0)
                    .set(Job::getLastSeenAt, now);
        }
        jobMapper.update(null, update);

        // T92：上下线改变了"在招岗位池"，推荐结果必须跟着变。
        // 删筛选项/统计缓存 + bump 池版本号（match-service 的推荐缓存靠它失效）。
        // 放在 notify 之前：先保证数据口径是对的，再谈通知。
        jobCache.evictOnJobChange();
        jobCache.bumpPoolVersion();

        // T78 ④-5：状态改完之后才通知投稿人（顺序不能反 —— 先通知"已通过"、
        // 结果状态没改成功，就是一条撒谎的通知）。
        notifySubmitter(job, status);

        log.info("岗位状态变更：jobId={}, {}→{}, reason={}", jobId, job.getStatus(), status,
                status == 0 ? normalizeOfflineReason(reason) : "恢复上线");
    }

    // ==================== T102：下架闭环 ====================

    /** 下架原因：管理员手动。 */
    public static final String OFFLINE_REASON_MANUAL = "manual";
    /** 下架原因：详情页连续打不开（采集器上报）。 */
    public static final String OFFLINE_REASON_DETAIL_404 = "detail_404";
    /** 下架原因：超过 N 天没在任何列表里出现（每日扫描）。 */
    public static final String OFFLINE_REASON_NOT_IN_LIST_7D = "not_in_list_7d";

    /** 连续几次未命中才判定下架。做成常量是为了让文档、日志、采集器口径只有一处。 */
    public static final int MISS_THRESHOLD = 3;

    /** 每日扫描单批上限：一次锁太多行会拖慢列表查询。 */
    private static final int STALE_BATCH_LIMIT = 500;

    /** T162 预览样本条数上限（工单要求"最多 10 条"）。 */
    private static final int PREVIEW_SAMPLE_LIMIT = 10;

    /**
     * T162：下架扫描的比例护栏阈值 —— 允许一次扫描最多动"在招岗位"的多大比例。
     *
     * <p><b>为什么默认 0.3 而不是更高</b>：日常健康状态下这个比例应当是"个位数千分比"
     * —— 采集每天 5 轮，7 天没被看到的岗位本来就是少数。一旦超过 30%，说明的多半不是
     * "岗位失效得多"，而是<b>采集那条链路断了</b>（本项目 10-29 之后实测为 95.6%，
     * 一条 not_in_list_7d 都没有，正是这个形态）。
     *
     * <p><b>为什么放在 job-service 而不是 admin-service</b>：判定用的两条 COUNT 都在本服务，
     * 护栏逻辑若放调用方，就得先知道"候选全量"和"在招总数"两个数才能判 —— 那等于把
     * 口径拆成两份，定时任务与手动入口各写一遍，迟早分叉。放在这里，
     * <b>所有入口（cron / manual）天然共用同一道闸</b>。
     */
    @Value("${app.job.offline-sweep.max-ratio:0.3}")
    private double maxRatio;

    @Override
    public Map<String, Object> reportMiss(Long jobId, String reason) {
        Job job = jobMapper.selectById(jobId);
        if (job == null) {
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }

        // 用 SQL 自增而不是"读-改-写"：采集器重试时会并发上报同一条，
        // 读改写会互相覆盖，少记一次就意味着晚一次下架。
        LambdaUpdateWrapper<Job> inc = new LambdaUpdateWrapper<>();
        inc.eq(Job::getId, jobId).setSql("miss_count = miss_count + 1");
        jobMapper.update(null, inc);

        Job latest = jobMapper.selectById(jobId);
        int miss = latest.getMissCount() == null ? 0 : latest.getMissCount();
        boolean offlineNow = false;

        if (miss >= MISS_THRESHOLD && Integer.valueOf(1).equals(latest.getStatus())) {
            String finalReason = hasText(reason)
                    ? truncate(reason.trim(), 200) : OFFLINE_REASON_DETAIL_404;
            jobMapper.offlineBatch(List.of(jobId), LocalDateTime.now(), finalReason);
            offlineNow = true;
            jobCache.evictOnJobChange();
            jobCache.bumpPoolVersion();
            log.warn("岗位连续 {} 次未命中，已自动下架：jobId={}, reason={}", miss, jobId, finalReason);
        } else {
            log.info("岗位未命中上报：jobId={}, missCount={}/{}", jobId, miss, MISS_THRESHOLD);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("jobId", jobId);
        data.put("missCount", miss);
        data.put("offline", offlineNow);
        data.put("status", offlineNow ? 0 : latest.getStatus());
        return data;
    }

    @Override
    public Map<String, Object> reportSeen(Long jobId) {
        Job job = jobMapper.selectById(jobId);
        if (job == null) {
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }

        LocalDateTime now = LocalDateTime.now();
        LambdaUpdateWrapper<Job> update = new LambdaUpdateWrapper<>();
        update.eq(Job::getId, jobId)
                .set(Job::getLastSeenAt, now)
                .set(Job::getMissCount, 0);
        jobMapper.update(null, update);

        // 刻意不改 status：已下架的岗位不会因为"又能打开了"自动复活。
        // 任务2-4 的取舍 —— 自动恢复会让"今天恢复、明天又下架"来回抖，
        // 而这种抖动对用户来说比"多等一天"更难受。
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("jobId", jobId);
        data.put("lastSeenAt", now);
        data.put("missCount", 0);
        data.put("status", job.getStatus());
        return data;
    }

    @Override
    public Map<String, Object> previewOfflineSweep(int days) {
        int thresholdDays = days <= 0 ? 7 : days;

        // 三条 SQL 全是 SELECT，本方法<b>一个写操作都没有</b>：没有 offlineBatch、
        // 没有 evictOnJobChange、没有 bumpPoolVersion。这不是"忘了加"，是 T162 的本体要求 ——
        // 预览的全部价值在于"我可以先看一眼再决定"，一旦它顺手清了缓存，
        // 被它影响的就不只是"看一眼"这件事了。
        long totalActive = jobMapper.countActiveJobs();
        long candidates = jobMapper.countStaleJobs(thresholdDays);
        double ratio = ratioOf(candidates, totalActive);

        Map<String, Object> bySource = new LinkedHashMap<>();
        for (Map<String, Object> row : jobMapper.countStaleBySource(thresholdDays)) {
            if (row == null || row.get("source") == null) {
                continue;
            }
            bySource.put(String.valueOf(row.get("source")), toLong(row.get("cnt")));
        }

        // 最多 10 条：样本是用来"看出这是采集停了"的，不是用来导出的。
        List<Map<String, Object>> sample = jobMapper.selectStaleSample(thresholdDays, PREVIEW_SAMPLE_LIMIT);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", thresholdDays);
        data.put("candidates", candidates);
        data.put("totalActive", totalActive);
        data.put("ratio", ratio);
        data.put("bySource", bySource);
        data.put("sample", sample == null ? List.of() : sample);
        // 预览也把"这一轮会不会被护栏挡下"算出来：否则操作人看到 95.6% 还得自己去比阈值，
        // 而错误的心理预期（"预览能跑，真跑应该也能跑"）正是本单要消掉的东西。
        data.put("maxRatio", maxRatio);
        data.put("wouldBeRejected", exceedsGuard(candidates, totalActive, maxRatio));
        return data;
    }

    @Override
    public Map<String, Object> offlineStaleJobs(int days, boolean force, String trigger) {
        int thresholdDays = days <= 0 ? 7 : days;
        // 触发方式只用于审计（cron / manual）；空值不抛异常，记成 unknown 即可 ——
        // 审计字段缺失不该让一次"本来会被护栏拦住"的扫描变成 500。
        String by = (trigger == null || trigger.isBlank()) ? "unknown" : trigger.trim();

        // 【T162 护栏 · 第一道也是唯一一道】判定用全量候选，与批次上限无关（见 countStaleJobs 的注释）。
        long totalActive = jobMapper.countActiveJobs();
        long candidates = jobMapper.countStaleJobs(thresholdDays);
        double ratio = ratioOf(candidates, totalActive);

        if (!force && exceedsGuard(candidates, totalActive, maxRatio)) {
            // 审计先行：先落 WARN 再抛，保证"被拒绝"这件事一定留下痕迹。
            // （若放在 catch 里写，一旦调用方改了异常处理，日志就跟着消失。）
            log.warn("岗位下架扫描被护栏拒绝：trigger={}, days={}, candidates={}, totalActive={}, ratio={}, "
                            + "maxRatio={}, force={}, offline=0, result=REJECTED",
                    by, thresholdDays, candidates, totalActive, ratio, maxRatio, force);
            throw new OfflineSweepGuardException(thresholdDays, candidates, totalActive, ratio, maxRatio,
                    buildRejectMessage(thresholdDays, candidates, totalActive, ratio, maxRatio));
        }

        // 走到这里说明放行。注意 candidates 是"全量"，实际这一轮只处理至多 STALE_BATCH_LIMIT 条 ——
        // 两个数都进日志，否则"报了 1565 却只下架 500"在外面看就是个 bug。
        List<Long> ids = jobMapper.selectStaleIds(thresholdDays, STALE_BATCH_LIMIT);
        int offline = 0;
        if (!ids.isEmpty()) {
            offline = jobMapper.offlineBatch(ids, LocalDateTime.now(), OFFLINE_REASON_NOT_IN_LIST_7D);
            jobCache.evictOnJobChange();
            jobCache.bumpPoolVersion();
        }

        // 每一次执行（含 force 越过）都留 WARN：这是会改变用户可见内容的动作，
        // 与"下架 0 条"的日常例行不同，用 INFO 会淹没在日志里。
        log.warn("岗位下架扫描执行完成：trigger={}, days={}, candidates={}, totalActive={}, ratio={}, "
                        + "maxRatio={}, force={}, batchLimit={}, offline={}, result=EXECUTED",
                by, thresholdDays, candidates, totalActive, ratio, maxRatio, force,
                STALE_BATCH_LIMIT, offline);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", thresholdDays);
        data.put("candidates", candidates);
        data.put("totalActive", totalActive);
        data.put("ratio", ratio);
        data.put("offline", offline);
        data.put("force", force);
        data.put("trigger", by);
        // 单批上限单独回传：candidates=1565 而 offline=500 时，调用方要能解释这个差额，
        // 而不是以为"脏数据"或"有些行没更新到"。
        data.put("batchLimit", STALE_BATCH_LIMIT);
        data.put("remaining", Math.max(0, candidates - offline));
        return data;
    }

    /** 候选 / 在招，保留 3 位小数；分母为 0 时返回 0（没有在招岗位就不存在"比例失控"）。 */
    private static double ratioOf(long candidates, long totalActive) {
        if (totalActive <= 0) {
            return 0d;
        }
        return Math.round((double) candidates / totalActive * 1000d) / 1000d;
    }

    /**
     * 比例是否越线。
     *
     * <p><b>用"严格大于"而不是"大于等于"</b>：正好等于阈值时放行。
     * 阈值语义是"最多允许下架这么多"，配 0.3 就是允许 30%；
     * 若做成 {@code >=}，配置写 0.3 实际只允许 29.9%，配置的含义会和字面不一致。
     */
    private static boolean exceedsGuard(long candidates, long totalActive, double threshold) {
        if (totalActive <= 0) {
            return false;
        }
        return (double) candidates / totalActive > threshold;
    }

    /**
     * 拒绝文案。
     *
     * <p>措辞是<b>按工单逐字要求</b>写的：必须出现「候选 X / 在招 Y = Z%，超过阈值 W%」，
     * 并给出两条出路（先采集 / 确认后 force）。原因是这段话会原样出现在管理端界面上，
     * 半夜看到这条消息的人和半年后看到报告的人，都要能<b>只看这一句</b>就知道该怎么办。
     */
    private static String buildRejectMessage(int days, long candidates, long totalActive,
                                             double ratio, double threshold) {
        return String.format(
                "拒绝执行岗位下架扫描：候选 %d / 在招 %d = %s，超过阈值 %s。"
                        + "这会把 %s 的在招岗位一次性下架，通常意味着采集停了（last_seen_at 没被刷新）"
                        + "而不是岗位真的失效；先跑一轮采集刷新 last_seen_at，"
                        + "或确认后用 force=true 强制执行。",
                candidates, totalActive, percent(ratio), percent(threshold), percent(ratio));
    }

    /**
     * 比例转百分比文本：{@code 0.956 → "95.6%"}、{@code 0.3 → "30%"}。
     *
     * <p>整百分比不补 {@code .0}：阈值 0.3 在文案里写成「30%」比「30.0%」更像人话，
     * 而 95.6% 保留一位小数才不至于把"几乎全站"说成"96%"而看不出严重程度。
     */
    private static String percent(double value) {
        double p = Math.round(value * 1000d) / 10d;
        if (p == Math.rint(p)) {
            return (long) p + "%";
        }
        return String.format("%.1f%%", p);
    }

    /** JDBC 聚合列可能是 Long/BigInteger/Integer，统一转 long（order by cnt 的别名值不走实体映射）。 */
    private static long toLong(Object v) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        return v == null ? 0L : Long.parseLong(String.valueOf(v));
    }

    /** 下架原因归一：空值→manual，超长按列宽截断（不为长度报 400，那会让人干脆不写）。 */
    private static String normalizeOfflineReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return OFFLINE_REASON_MANUAL;
        }
        return truncate(reason.trim(), 200);
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    /** 按字符截断（不是字节），中文不会被切坏。 */
    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    /**
     * 投稿审核结果通知（T78 ④-5）。
     *
     * <p><b>只对用户投稿生效</b>（{@code source=user_submit}）：采集入库的岗位没有投稿人，
     * 而且管理员的日常"下架"动作不该给谁发通知。
     *
     * <p><b>收件人怎么来</b>：{@code job} 表没有投稿人列（工单 §D 禁止改表），
     * 投稿时写的那条 {@code JOB_SUBMIT_RECEIVED} 通知（{@code user_id}=投稿人、
     * {@code biz_id}=jobId）是唯一关联存储，这里按 (type,biz_type,biz_id) 反查回来。
     *
     * <p><b>失败为什么只记日志、不回滚状态</b>（与投稿那边的强事务刻意不同）：
     * 上下线是运维动作 —— "把一条不该公开的岗位下线"这件事<b>不能被通知表的问题挡住</b>。
     * 投稿那边则相反：通知行就是"谁投的"这条事实本身，丢掉它这条投稿永远等不到结果，
     * 所以那边是 {@code @Transactional} 一荣俱荣、一损俱损。
     * 这个不对称是有意的，报告里单独写了。
     *
     * <p>幂等：同一状态重复点，{@code uk_notify_idem} 唯一键挡掉（影响 0 行）；
     * 但"通过 → 驳回"会留下两条不同类型的通知 —— 那两次动作确实都发生过，
     * 不该被去重抹掉。
     */
    private void notifySubmitter(Job job, Integer status) {
        if (!JobSubmitServiceImpl.SOURCE_USER_SUBMIT.equals(job.getSource())) {
            return;
        }
        Long submitterId;
        try {
            submitterId = notificationMapper.selectUserId(
                    NotificationType.JOB_SUBMIT_RECEIVED.getCode(),
                    NotificationType.JOB_SUBMIT_RECEIVED.getBizType(),
                    job.getId());
        } catch (Exception e) {
            log.error("审核通知失败：反查投稿人异常 jobId={}", job.getId(), e);
            return;
        }
        if (submitterId == null) {
            // 查不到不等于要编一个：可能是投稿时的通知行被清掉了，或这条 source 是手工改的。
            log.warn("审核通知跳过：jobId={} 的投稿人反查不到（无 JOB_SUBMIT_RECEIVED 行）", job.getId());
            return;
        }

        NotificationType type = Integer.valueOf(1).equals(status)
                ? NotificationType.JOB_SUBMIT_APPROVED
                : NotificationType.JOB_SUBMIT_REJECTED;
        String title = truncateNotify("投稿" + (Integer.valueOf(1).equals(status) ? "已通过" : "未通过")
                + "：" + job.getTitle(), 120);
        String content = truncateNotify(Integer.valueOf(1).equals(status)
                ? "你投稿的《" + job.getTitle() + "》（" + job.getCompanyName() + " · " + job.getCity()
                  + "）已通过审核并上线，其他求职者现在能在职位列表里看到它。"
                : "你投稿的《" + job.getTitle() + "》（" + job.getCompanyName() + " · " + job.getCity()
                  + "）未通过审核，不会出现在公开职位列表里。"
                  + "如果是信息不全或出处存疑，可以补充后重新投稿；也可以走「问题反馈」告诉我们原因。", 500);
        try {
            int created = notificationMapper.insertIfAbsent(
                    submitterId, type.getCode(), title, content, type.getBizType(), job.getId());
            log.info("投稿审核通知：jobId={}, submitterId={}, status={}, created={}",
                    job.getId(), submitterId, status, created);
        } catch (Exception e) {
            log.error("审核通知写入失败（状态已生效，通知丢失）：jobId={}, submitterId={}",
                    job.getId(), submitterId, e);
        }
    }

    /** 通知文案按列宽截断（title 120 / content 500，见 e3_notification.sql）。 */
    private static String truncateNotify(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max - 1) + "…";
    }

    @Override
    public List<Map<String, Object>> typeDistribution() {
        return jobMapper.countByType();
    }

    @Override
    public Map<String, Object> crawlSummary() {
        return jobMapper.crawlSummary();
    }

    @Override
    public List<Map<String, Object>> crawlStats(int days) {
        // days 由前端传入，兜个底防止算出个离谱的区间
        return jobMapper.countByDate(Math.max(1, Math.min(days, 365)));
    }

    // ==================== T19：招聘方身份与岗位可信度 ====================

    @Override
    public EmployerStatsResponse employerStats() {
        List<Job> all = activeJobsWithComputedFields();

        EmployerStatsResponse response = new EmployerStatsResponse();
        response.setTotalJobs(all.size());

        long industryFilled = all.stream()
                .filter(job -> job.getIndustry() != null && !job.getIndustry().isBlank())
                .count();
        response.setIndustryFilled((int) industryFilled);
        response.setIndustryCoverageRate(all.isEmpty() ? 0.0 : (double) industryFilled / all.size());

        // 四类 + UNKNOWN 全部列出，包括计数为 0 的 —— 计数 0 本身也是信息
        // （比如"库里一条外包岗都没有"意味着我们的识别规则可能有问题，值得去看）。
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String type : List.of(EmployerTypeConstants.DIRECT, EmployerTypeConstants.HEADHUNTER,
                EmployerTypeConstants.STAFFING, EmployerTypeConstants.OUTSOURCING,
                EmployerTypeConstants.UNKNOWN)) {
            counts.put(type, 0L);
        }
        for (Job job : all) {
            String type = job.getEmployerType() == null ? EmployerTypeConstants.UNKNOWN : job.getEmployerType();
            counts.merge(type, 1L, Long::sum);
        }

        List<Map<String, Object>> typeCounts = new ArrayList<>();
        counts.forEach((type, count) -> typeCounts.add(Map.of(
                "type", type,
                "label", EmployerTypeConstants.labelOf(type),
                "count", count
        )));
        response.setEmployerTypeCounts(typeCounts);
        response.setNote("身份由 job.title / company_name / industry / description 按固定规则推导，"
                + "全部可离线复现；industry 为空是采集覆盖不足（T17 有意不回填、不编造），"
                + "覆盖率随滴灌采集自然上升。");
        return response;
    }

    @Override
    public CredibilityReportResponse credibilityReport(Long jobId) {
        Job job = jobMapper.selectById(jobId);
        if (job == null) {
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }

        JobDescriptionParser.ParsedDescription parsed = JobDescriptionParser.parse(job.getDescription());
        EmployerTypeResult employerType = EmployerTypeClassifier.classify(
                job.getTitle(), job.getCompanyName(), job.getIndustry(), job.getDescription(), parsed);

        // T29：带上已缓存的工商核验结论。
        // 关键：loadCached 只读缓存、不调 CLI —— 打开一次详情页不能烧掉额度。
        // 没核验过时它返回 UNCHECKED，评估器据此不产生任何新信号，
        // 因此这条岗位的等级与 T23 完全一致。
        CompanyVerification verification = companyVerifyService.loadCached(job.getCompanyName());
        CredibilityResult credibility =
                CredibilityEvaluator.evaluate(job, employerType, parsed, buildContext(), verification);

        // T96：组装过程抽到 toReport，与批量接口共用同一段 ——
        // 单条与批量若各组装一遍，改免责说明这类文案时迟少改一处，
        // 表现就是"同一个岗位在两个页面上的说明文字不一样"。
        return toReport(job, employerType, verification,
                credibility.getLevel(), credibility.getLevelLabel(),
                credibility.getSignals(), credibility.getScore(), false);
    }

    @Override
    public Map<Long, CredibilityReportResponse> credibilityReportBatch(List<Long> jobIds) {
        List<Long> ids = distinctKeepOrder(jobIds);
        Map<Long, CredibilityReportResponse> reports = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return reports;
        }

        // ① 一次 SQL 取回全部岗位（只取评估要读的列，不含 raw_text）。
        Map<Long, Job> found = new LinkedHashMap<>();
        for (Job job : jobMapper.selectCredibilityInputs(ids)) {
            found.put(job.getId(), job);
        }

        // ② 跨岗位上下文与工商核验缓存各构建一次，全批共用。
        //    这两步才是"批量"与"循环调 20 次单条"真正的差别：它们的开销与条数无关，
        //    单条调用时每条都要重做一遍（上下文 3 条 SQL + 核验缓存 1 条）。
        CredibilityContext context = buildContext();
        Map<String, CompanyVerification> verifications =
                companyVerifyService.loadCachedBatch(companyNamesOf(found.values()));

        for (Long id : ids) {
            Job job = found.get(id);
            if (job == null) {
                // 推荐结果里可能夹着已被删除的岗位。为一条缺失让整批失败，
                // 前端就一屏可信度都刷不出来 —— 缺失的 id 给 null，由前端整行不渲染。
                reports.put(id, null);
                continue;
            }

            // 身份与描述解析仍然每条现算：它们是纯文本规则（不看别的岗位、不看核验），
            // 成本是纯 CPU，且与单条接口逐字同源（见 decorate 的注释）。
            JobDescriptionParser.ParsedDescription parsed =
                    JobDescriptionParser.parse(job.getDescription());
            EmployerTypeResult employerType = EmployerTypeClassifier.classify(
                    job.getTitle(), job.getCompanyName(), job.getIndustry(),
                    job.getDescription(), parsed);
            CompanyVerification verification = verifications.get(job.getCompanyName());
            if (verification == null) {
                // loadCachedBatch 对传入的每个名字都有返回值，这里只是防御：
                // 真落到这条分支说明上游契约变了，宁可多查一次也不能把 null 喂给评估器。
                verification = companyVerifyService.loadCached(job.getCompanyName());
            }

            // ③ 判级逻辑仍然是 CredibilityEvaluator 那一份 —— 本方法没有第二套规则。
            //    差别只在"能不能直接用库里算好的结论"：能（level + signals 都在且核验未更新）
            //    → 直接读，零重算；不能 → 现算并回写，下次就走读。
            //    needSignals=true：报告要回显信号清单，与单条接口一致。
            boolean fromCache = credibilityPersistence.fillFromCacheOrCompute(
                    job, context, verification, true);

            reports.put(id, toReport(job, employerType, verification,
                    job.getCredibilityLevel(),
                    CredibilityEvaluator.labelOfLevel(job.getCredibilityLevel()),
                    job.getCredibilitySignals(),
                    // 分数只存在于实时计算的过程里，没有落库（见 CredibilityReportResponse#credibilityScore）。
                    // 读库命中时它就是"没算过"，填 null，不编一个代表分出来。
                    fromCache ? null : job.getCredibilityScore(),
                    fromCache));
        }
        return reports;
    }

    /**
     * 报告组装（单条与批量共用）。
     *
     * @param score 内部排序分；<b>允许为 null</b>（批量读库命中时分数无从还原）
     * @param cached 这份结论是库里读的还是这次算的
     */
    private CredibilityReportResponse toReport(Job job,
                                               EmployerTypeResult employerType,
                                               CompanyVerification verification,
                                               String level,
                                               String levelLabel,
                                               List<CredibilitySignal> signals,
                                               Integer score,
                                               boolean cached) {
        CredibilityReportResponse response = new CredibilityReportResponse();
        response.setJobId(job.getId());
        response.setTitle(job.getTitle());
        response.setCompanyName(job.getCompanyName());
        response.setEmployerType(employerType.getType());
        response.setEmployerTypeLabel(employerType.getLabel());
        response.setCredibilityLevel(level);
        response.setCredibilityLabel(levelLabel);
        response.setCredibilityScore(score);
        response.setSignals(signals);
        response.setCompanyVerification(verification);
        response.setCached(cached);
        // T29 更新了这句免责说明：原文写的是"平台未接入工商核验"，现在这句话不成立了。
        // 留着它会让接口返回自相矛盾 —— 一边给核验结论，一边说没接核验。
        response.setDisclaimer("本结果是按固定规则对**已采集文本**做的可信度分级，"
                + "不是对岗位真假的判决。工商主体核验（如已执行）来自第三方工商数据，"
                + "只反映**企业主体的登记信息**，同样不构成对具体岗位真伪的判断。");
        return response;
    }

    /** 去重但保持传入顺序：响应顺序与入参一致，前端对得上号。 */
    private static List<Long> distinctKeepOrder(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return new ArrayList<>();
        }
        List<Long> out = new ArrayList<>(ids.size());
        Set<Long> seen = new LinkedHashSet<>();
        for (Long id : ids) {
            if (id != null && seen.add(id)) {
                out.add(id);
            }
        }
        return out;
    }

    /** 一批岗位涉及的公司名（去重、去空），给核验缓存批量查询用。 */
    private static List<String> companyNamesOf(Collection<Job> jobs) {
        List<String> names = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Job job : jobs) {
            String name = job == null ? null : job.getCompanyName();
            if (name != null && !name.isBlank() && seen.add(name)) {
                names.add(name);
            }
        }
        return names;
    }

    @Override
    public CredibilityStatsResponse credibilityStats() {
        // T92：这层缓存是第二道保险 —— 统计页同时被多个人打开时不必每次都查库。
        // TTL 5min，入库时失效。T92b：缓存命中 ~30-50ms，未命中走下面两列查询。
        CredibilityStatsResponse cached =
                jobCache.get(JobCacheService.K_CREDIBILITY_STATS, CredibilityStatsResponse.class);
        if (cached != null) {
            return cached;
        }

        // T92b：冷路径只取两列（credibility_level + credibility_signals）。
        // 原来这里走 selectAllMatchingForStats（SELECT *，含 raw_text）+ decorate()
        // 逐条 parse/classify/evaluate —— 892 条实测 5354ms，比 T92 之前的 1142ms 还慢。
        // 统计真正要的只有"等级分布"和"信号命中数"，两列就够，description / raw_text 都不需要。
        List<Map<String, Object>> rows = jobMapper.selectCredibilityStatsRows(
                null, null, null, null, null, null, null, null, null, salaryNumericFilterEnabled, salaryOverlapFilterEnabled, null, null);

        // 没算过的岗位（level 或 signals 任一为 NULL）不能靠猜：直接按 L5 + 无信号处理
        // 会把"没回填"伪装成"这条岗位真的可疑"。所以这种时候整体退回实时计算分支 ——
        // 慢，但数是对的。正常情况 pending=0（T92 已全量回填，入库链路也会算好）。
        long pending = rows.stream()
                .filter(r -> r.get("level") == null || r.get("signalsJson") == null)
                .count();
        List<StatRow> statRows;
        if (pending > 0) {
            log.warn("可信度统计：{} 条岗位尚未回填，走实时计算兜底"
                    + "（先跑一次 /api/job/admin/backfill-credibility 可恢复到快路径）", pending);
            statRows = legacyStatRows();
        } else {
            statRows = new ArrayList<>(rows.size());
            for (Map<String, Object> row : rows) {
                statRows.add(new StatRow((String) row.get("level"),
                        credibilityPersistence.parseSignals((String) row.get("signalsJson"))));
            }
        }

        CredibilityStatsResponse response = new CredibilityStatsResponse();
        response.setTotalJobs(statRows.size());

        Map<String, Long> levelCounts = new LinkedHashMap<>();
        for (String level : CredibilityConstants.FILTER_LEVELS) {
            levelCounts.put(level, 0L);
        }
        for (StatRow row : statRows) {
            String level = row.level() == null ? CredibilityConstants.L5 : row.level();
            levelCounts.merge(level, 1L, Long::sum);
        }

        List<Map<String, Object>> levels = new ArrayList<>();
        levelCounts.forEach((level, count) -> levels.add(Map.of(
                "level", level,
                "label", levelLabel(level),
                "count", count
        )));
        response.setLevelCounts(levels);

        // 信号命中数：读库里已经算好的清单数一遍，不重跑评估器。
        //
        // ⚠️ 输出顺序有讲究：下面是"按命中数倒序"，但 ADS_KEYWORDS 与 STAFFING_LICENSE
        //    的命中数并列（都是 7），并列时的相对位置由 LinkedHashMap 的首次出现顺序决定，
        //    也就是遍历岗位的顺序。所以那条 SQL 保留了 ORDER BY published_at DESC, id DESC
        //    —— 不是为了排序本身，而是为了让并列项的展示顺序稳定（详见 JobMapper.xml）。
        Map<String, Long> signalCounts = new LinkedHashMap<>();
        Map<String, String> signalLabels = new LinkedHashMap<>();
        Map<String, String> signalRisks = new LinkedHashMap<>();
        for (StatRow row : statRows) {
            List<CredibilitySignal> signals = row.signals();
            if (signals == null) {
                continue;
            }
            for (CredibilitySignal signal : signals) {
                signalCounts.merge(signal.getCode(), 1L, Long::sum);
                signalLabels.putIfAbsent(signal.getCode(), signal.getCodeLabel());
                signalRisks.putIfAbsent(signal.getCode(), signal.getRiskLevel());
            }
        }

        List<Map<String, Object>> signals = new ArrayList<>();
        // 按命中数倒序：哪类问题最多排最前，这才是这个统计该回答的问题
        signalCounts.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue(), a.getValue()))
                .forEach(entry -> signals.add(Map.of(
                        "code", entry.getKey(),
                        "codeLabel", signalLabels.getOrDefault(entry.getKey(), entry.getKey()),
                        "riskLevel", signalRisks.getOrDefault(entry.getKey(), ""),
                        "count", entry.getValue()
                )));
        response.setSignalCounts(signals);
        response.setNote("等级由 100 分起扣的规则累加得出，同一岗位任意时刻评估结果一致。"
                + "L4/L5 表示可复核的负面信号较多，不代表该岗位是虚假招聘。");
        jobCache.set(JobCacheService.K_CREDIBILITY_STATS, response, JobCacheService.TTL_CREDIBILITY_STATS);
        return response;
    }

    // ==================== T96 任务2：管理端「数据质量」 ====================

    /**
     * 「有 JD」的字符数下界（T100 定，T103 换口径后沿用同一个值）。
     *
     * <p>80 是"够写清岗位职责 + 任职要求"的经验值，<b>不是从数据里推出来的</b>，
     * 所以它会被原样回显在响应里，而不是埋在代码里变成一个魔法数字。
     *
     * <p><b>T103 改的是"在哪一列上量这个长度"</b>：以前量 {@code description}，
     * 而那一列同时存着标签串（`行业：…；规模：…；招聘者：…`），
     * 长标签串也被算成有 JD（修前实测 boss 121 条、zhilian 56 条纯标签串被计入）。
     * 现在只量 {@code jd_text} —— 它按定义只放正文。
     */
    private static final int JD_MIN_LENGTH = 80;

    @Override
    public DataQualityResponse dataQuality() {
        // 缓存 60 秒：这是三条全库聚合（其中一条还 JOIN 了 job_skill），
        // 而"数据有多完整"这件事一分钟变一次都算快 —— 卡片要的是量级，不是实时值。
        // 用 Redis 而不是本地内存：管理端请求可能落到任意一个实例上，
        // 本地缓存会让两个实例给出两个不同的数（那比慢更糟，因为它看起来像数据错了）。
        DataQualityResponse cached =
                jobCache.get(JobCacheService.K_DATA_QUALITY, DataQualityResponse.class);
        if (cached != null) {
            Long ttl = jobCache.ttlSeconds(JobCacheService.K_DATA_QUALITY);
            cached.setCached(true);
            cached.setCacheTtlSeconds(ttl == null ? null : ttl.intValue());
            return cached;
        }

        DataQualityResponse response = buildDataQuality();
        jobCache.set(JobCacheService.K_DATA_QUALITY, response, JobCacheService.TTL_DATA_QUALITY);
        response.setCached(false);
        return response;
    }

    private DataQualityResponse buildDataQuality() {
        DataQualityResponse response = new DataQualityResponse();
        response.setJdMinLength(JD_MIN_LENGTH);

        List<DataQualityResponse.SourceQualityRow> rows = new ArrayList<>();
        long total = 0L;
        for (Map<String, Object> r : jobMapper.selectDataQualityBySource(JD_MIN_LENGTH)) {
            DataQualityResponse.SourceQualityRow row = new DataQualityResponse.SourceQualityRow();
            row.setSource(asText(r.get("source")));
            row.setJobs(asLong(r.get("jobs")));
            row.setWithJd(asLong(r.get("withJd")));
            row.setWithSkills(asLong(r.get("withSkills")));
            row.setJdRate(percent(row.getWithJd(), row.getJobs()));
            row.setSkillRate(percent(row.getWithSkills(), row.getJobs()));
            rows.add(row);
            total += row.getJobs();
        }
        response.setBySource(rows);
        response.setTotal(total);

        // T102：已下架情况。与上面的 bySource 不同口径 —— bySource 只数 status=1，
        // 这里数的是"已经下架、且说得出原因"的那部分，两者没有重叠。
        response.setOfflineCount(jobMapper.countOffline());
        response.setOfflineByReason(jobMapper.countOfflineByReason());

        // 等级分布按 L1→L5 固定顺序输出（Map 直接吐出来会是乱序，卡片上跳来跳去很难读）。
        // 库里 level 为 NULL 的行（理论上 T92 已全量回填）单独归到 UNKNOWN ——
        // 把它们悄悄算进某个等级，等于把"还没评估"伪装成"评估过了"。
        Map<String, Long> counts = new LinkedHashMap<>();
        long unknown = 0L;
        for (Map<String, Object> r : jobMapper.selectCredibilityLevelCounts()) {
            String level = asText(r.get("level"));
            long cnt = asLong(r.get("cnt"));
            if (level == null) {
                unknown += cnt;
            } else {
                counts.merge(level, cnt, Long::sum);
            }
        }
        Map<String, Object> credibility = new LinkedHashMap<>();
        for (String level : List.of(CredibilityConstants.L1, CredibilityConstants.L2,
                CredibilityConstants.L3, CredibilityConstants.L4, CredibilityConstants.L5)) {
            credibility.put(level, counts.getOrDefault(level, 0L));
        }
        if (unknown > 0L) {
            credibility.put("UNKNOWN", unknown);
        }
        response.setCredibility(credibility);

        // 新鲜度三桶（互斥）。只取三个桶，total 用上面 bySource 累加的结果 ——
        // 两者都只数 status=1，应当相等；不相等说明 SQL 口径被人改过一边。
        Map<String, Object> raw = jobMapper.selectFreshnessBuckets();
        Map<String, Object> fresh = new LinkedHashMap<>();
        fresh.put("last7d", asLong(raw == null ? null : raw.get("last7d")));
        fresh.put("last30d", asLong(raw == null ? null : raw.get("last30d")));
        fresh.put("older", asLong(raw == null ? null : raw.get("older")));
        response.setFresh(fresh);

        response.setNote("仅统计 status=1 的在线岗位（与 /api/job/freshness-stats 同口径）；"
                + "「有 JD」= jd_text 非空且字符数 ≥ " + JD_MIN_LENGTH + "（按字符不是字节；"
                + "T103 起只看 jd_text 这一列，不再按 description 算 —— "
                + "description 存的是行业/规模/招聘者这类标签串，它的长度不代表有 JD）；"
                + "「有技能」= job_skill 中存在该岗位的记录；"
                + "新鲜度按采集时间 created_at 分三桶（≤7 天 / 8–30 天 / >30 天），三者互斥。"
                + "覆盖率低说明采集源返回字段不全，不是系统算错。");
        return response;
    }

    private static double percent(long part, long total) {
        if (total <= 0L) {
            return 0d;
        }
        return Math.round(part * 1000.0 / total) / 10.0;
    }

    private static long asLong(Object value) {
        return value instanceof Number ? ((Number) value).longValue() : 0L;
    }

    private static String asText(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * T92：一次性回填存量岗位的可信度结论。
     *
     * <p>选"端点"不选"启动时检测 NULL 自动跑"的理由写在 Controller 的注释里，
     * 核心是：不把"服务能不能起来"和"这批数据算没算完"绑在一起。
     */
    @Override
    public int backfillCredibility(int limit) {
        return credibilityPersistence.backfill(limit);
    }

    @Override
    public long pendingCredibilityBackfill() {
        return credibilityPersistence.pendingBackfillCount();
    }

    // ==================== T29：工商主体核验（用户主动触发） ====================

    /**
     * 核验某个岗位所属公司的工商主体。<b>这是会消耗额度的动作</b>，
     * 只在用户点了"用天眼AI核验"时才该被调用。
     *
     * <p>拿的是 {@code job.company_name}，也就是库里的名字（可能是简称）——
     * 锚定成工商全名是核验器内部的事，调用方不需要先知道全名。
     */
    @Override
    public CompanyVerification verifyCompany(Long jobId, boolean force) {
        Job job = jobMapper.selectById(jobId);
        if (job == null) {
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }
        return companyVerifyService.verify(job.getCompanyName(), force);
    }

    /** 批量核验（≤10 家，超限 400）。 */
    @Override
    public CompanyVerifyBatchResponse verifyCompanies(CompanyVerifyRequest request) {
        CompanyVerifyRequest body = request != null ? request : new CompanyVerifyRequest();
        return companyVerifyService.verifyBatch(body.getNames(), body.isForce());
    }

    /** 额度说明文案。 */
    @Override
    public CompanyVerifyQuotaResponse verifyQuotaNote() {
        return companyVerifyService.quotaNote();
    }

    @Override
    public List<Map<String, Object>> refreshCandidates(String reason, int limit) {
        String normalized = normalizeReason(reason);
        int max = limit <= 0 ? RefreshConstants.DEFAULT_BATCH : Math.min(limit, RefreshConstants.MAX_BATCH);

        List<Job> all = jobMapper.selectAllMatching(null, null, null, null, null, null, null, null, null, null, false, salaryNumericFilterEnabled, salaryOverlapFilterEnabled, null, null, null, false);
        LocalDateTime now = LocalDateTime.now();

        List<Map<String, Object>> result = new ArrayList<>();
        for (Job job : all) {
            List<String> missing = missingFieldsOf(job, now, normalized);
            if (missing.isEmpty()) {
                continue;
            }
            RefreshKeywordExtractor.Keyword keyword = RefreshKeywordExtractor.extract(job.getTitle());
            // T43：采集时间口径（同名 key 也从 daysSinceUpdate 改成 daysSinceCollect，名字要说实话）
            Integer days = FreshnessUtils.daysSinceCollected(job.getCreatedAt(), now);

            // 用 LinkedHashMap 保序：字段顺序稳定，前端与报告里不会出现字段乱跳。
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("jobId", job.getId());
            row.put("title", job.getTitle());
            row.put("companyName", job.getCompanyName());
            row.put("city", job.getCity());
            row.put("keyword", keyword.getValue());
            row.put("keywordSource", keyword.getSource());
            row.put("keywordNote", keyword.getNote());
            row.put("missingFields", missing);
            row.put("daysSinceCollect", days);
            result.add(row);

            if (result.size() >= max) {
                break;
            }
        }
        return result;
    }

    @Override
    public List<Map<String, Object>> buildRefreshPlan(String reason, List<Long> jobIds, Integer limit) {
        String normalized = normalizeReason(reason);

        List<Job> targets;
        if (jobIds != null && !jobIds.isEmpty()) {
            // 指定了 jobIds：数量卡上限，且按传入顺序取，保证幂等（同样的输入给同样的输出）。
            if (jobIds.size() > RefreshConstants.MAX_BATCH) {
                throw new IllegalArgumentException(
                        "单次刷新最多 " + RefreshConstants.MAX_BATCH + " 条，本次传了 " + jobIds.size() + " 条");
            }
            targets = new ArrayList<>();
            for (Long id : jobIds) {
                Job job = jobMapper.selectById(id);
                if (job != null) {
                    targets.add(job);
                }
            }
        } else {
            int max = (limit == null || limit <= 0)
                    ? RefreshConstants.DEFAULT_BATCH
                    : limit;
            if (max > RefreshConstants.MAX_BATCH) {
                throw new IllegalArgumentException(
                        "单次刷新最多 " + RefreshConstants.MAX_BATCH + " 条，limit 传了 " + max);
            }
            // 复用候选列表的口径，保证"看到的候选"与"生成的计划"是同一批岗位。
            List<Map<String, Object>> candidates = refreshCandidates(normalized, max);
            targets = new ArrayList<>();
            for (Map<String, Object> candidate : candidates) {
                Job job = jobMapper.selectById(((Number) candidate.get("jobId")).longValue());
                if (job != null) {
                    targets.add(job);
                }
            }
        }

        List<Map<String, Object>> plan = new ArrayList<>();
        for (Job job : targets) {
            RefreshKeywordExtractor.Keyword keyword = RefreshKeywordExtractor.extract(job.getTitle());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("jobId", job.getId());
            row.put("keyword", keyword.getValue());
            row.put("keywordSource", keyword.getSource());
            row.put("city", job.getCity());
            row.put("action", RefreshConstants.ACTION_REFRESH);
            plan.add(row);
        }
        return plan;
    }

    @Override
    public Map<String, Object> statusSyncInfo(Long jobId) {
        Job job = jobMapper.selectById(jobId);
        if (job == null) {
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }
        RefreshKeywordExtractor.Keyword keyword = RefreshKeywordExtractor.extract(job.getTitle());

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jobId", job.getId());
        payload.put("currentStatus", job.getStatus());
        payload.put("sourceUrl", job.getSourceUrl());
        payload.put("keyword", keyword.getValue());
        payload.put("keywordSource", keyword.getSource());
        payload.put("syncPerformed", false);
        payload.put("reason", "真实同步需要去平台重新抓取该 URL，本轮禁止发起真实采集（风控刚解封）。"
                + "拿到上面的 sourceUrl + keyword 后，走 drip-collect.ps1 链路人工执行。");
        return payload;
    }

    /** reason 归一化：不认识的 reason 直接报错，而不是默默退化成"全量"。 */
    private static String normalizeReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason 必填，可选值：" + String.join(" / ", RefreshConstants.REASONS));
        }
        String trimmed = reason.trim();
        if (!RefreshConstants.REASONS.contains(trimmed)) {
            throw new IllegalArgumentException(
                    "不支持的 reason：" + trimmed + "，可选值：" + String.join(" / ", RefreshConstants.REASONS));
        }
        return trimmed;
    }

    /**
     * 这条岗位在给定 reason 下"缺什么"。返回空表示不缺 → 不是刷新候选。
     */
    private static List<String> missingFieldsOf(Job job, LocalDateTime now, String reason) {
        List<String> missing = new ArrayList<>();
        switch (reason) {
            case RefreshConstants.REASON_MISSING_INDUSTRY -> {
                if (isBlank(job.getIndustry())) {
                    missing.add("industry");
                }
            }
            case RefreshConstants.REASON_MISSING_SCALE -> {
                if (isBlank(job.getCompanyScale())) {
                    missing.add("company_scale");
                }
            }
            case RefreshConstants.REASON_STALE -> {
                // T43：与新鲜度同口径 —— 看采集时间，不看 updated_at。
                Integer days = FreshnessUtils.daysSinceCollected(job.getCreatedAt(), now);
                if (FreshnessUtils.needsRefresh(days)) {
                    missing.add("created_at(days=" + days + ")");
                }
            }
            default -> {
            }
        }
        return missing;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    @Override
    public FreshnessStatsResponse freshnessStats() {
        List<Job> all = jobMapper.selectAllMatching(null, null, null, null, null, null, null, null, null, null, false, salaryNumericFilterEnabled, salaryOverlapFilterEnabled, null, null, null, false);
        LocalDateTime now = LocalDateTime.now();

        FreshnessStatsResponse response = new FreshnessStatsResponse();
        response.setTotal(all.size());

        int fresh = 0;
        int aging = 0;
        int stale = 0;
        int veryStale = 0;
        int unknown = 0;

        // 按来源分组：T23/P3 引入智联后这里会多出一行。
        // 用 LinkedHashMap + 保序，保证输出的顺序稳定（每次请求返回同样的顺序）。
        Map<String, List<Job>> bySource = new LinkedHashMap<>();
        // T43：这两个是"最早/最新的采集时间"，取 created_at（不是 updated_at —— 见下）。
        LocalDateTime oldest = null;
        LocalDateTime latest = null;

        for (Job job : all) {
            Integer days = FreshnessUtils.daysSinceCollected(job.getCreatedAt(), now);
            String level = FreshnessUtils.levelOf(days);
            switch (level) {
                case FreshnessUtils.FRESH -> fresh++;
                case FreshnessUtils.AGING -> aging++;
                case FreshnessUtils.STALE -> stale++;
                case FreshnessUtils.VERY_STALE -> veryStale++;
                default -> unknown++;
            }

            String source = (job.getSource() == null || job.getSource().isBlank()) ? "未知" : job.getSource();
            bySource.computeIfAbsent(source, k -> new ArrayList<>()).add(job);

            LocalDateTime collected = job.getCreatedAt();
            if (collected != null) {
                oldest = (oldest == null || collected.isBefore(oldest)) ? collected : oldest;
                latest = (latest == null || collected.isAfter(latest)) ? collected : latest;
            }
        }

        response.setFresh(fresh);
        response.setAging(aging);
        response.setStale(stale);
        response.setVeryStale(veryStale);
        response.setUnknown(unknown);
        response.setOldestCollectedAt(oldest);
        response.setLatestCollectedAt(latest);

        List<FreshnessStatsResponse.SourceFreshness> sources = new ArrayList<>();
        for (Map.Entry<String, List<Job>> entry : bySource.entrySet()) {
            FreshnessStatsResponse.SourceFreshness item = new FreshnessStatsResponse.SourceFreshness();
            item.setSource(entry.getKey());
            item.setCount(entry.getValue().size());
            LocalDateTime srcOldest = null;
            LocalDateTime srcLatest = null;
            for (Job job : entry.getValue()) {
                LocalDateTime collected = job.getCreatedAt();
                if (collected == null) {
                    continue;
                }
                srcOldest = (srcOldest == null || collected.isBefore(srcOldest)) ? collected : srcOldest;
                srcLatest = (srcLatest == null || collected.isAfter(srcLatest)) ? collected : srcLatest;
            }
            item.setOldestCollectedAt(srcOldest);
            item.setLatestCollectedAt(srcLatest);
            sources.add(item);
        }
        response.setBySource(sources);
        return response;
    }

    /** 取回全部在招岗位并补上计算字段（统计接口的公共前置步骤）。 */
    private List<Job> activeJobsWithComputedFields() {
        List<Job> all = jobMapper.selectAllMatching(null, null, null, null, null, null, null, null, null, null, false, salaryNumericFilterEnabled, salaryOverlapFilterEnabled, null, null, null, false);
        decorate(all, buildContext());
        return all;
    }

    /**
     * T92b：统计只关心的两个值 —— 等级 + 信号清单。
     *
     * <p>快路径（读两列）和兜底路径（{@code SELECT *} + decorate 现算）都收敛到这个结构，
     * 后面的计数逻辑只有一份，不会出现"两条路数出来不一样"。
     */
    private record StatRow(String level, List<CredibilitySignal> signals) { }

    /**
     * T92b：兜底路径 —— 库里还有没回填的岗位时走这里。
     *
     * <p>与 T92 的做法相同（{@code SELECT *} + decorate 逐条现算），慢但结果正确。
     * 保留它是为了让"统计"永远是对的，而不只是在回填完之后才对：
     * 不回填就把 NULL 记成 L5，等于把"系统没算过"包装成"这条岗位有问题"。
     *
     * <p>回填完成后（pending=0）这条不会被触发。
     */
    private List<StatRow> legacyStatRows() {
        List<Job> all = jobMapper.selectAllMatchingForStats(null, null, null, null, null, null, null, null, null, salaryNumericFilterEnabled, salaryOverlapFilterEnabled, null, null);
        decorate(all, buildContext());
        List<StatRow> rows = new ArrayList<>(all.size());
        for (Job job : all) {
            rows.add(new StatRow(job.getCredibilityLevel(), job.getCredibilitySignals()));
        }
        return rows;
    }

    private static String levelLabel(String level) {
        return switch (level) {
            case CredibilityConstants.L1 -> CredibilityConstants.L1_LABEL;
            case CredibilityConstants.L2 -> CredibilityConstants.L2_LABEL;
            case CredibilityConstants.L3 -> CredibilityConstants.L3_LABEL;
            case CredibilityConstants.L4 -> CredibilityConstants.L4_LABEL;
            default -> CredibilityConstants.L5_LABEL;
        };
    }
}