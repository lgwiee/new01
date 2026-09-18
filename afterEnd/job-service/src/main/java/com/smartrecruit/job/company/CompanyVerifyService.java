package com.smartrecruit.job.company;

import com.smartrecruit.job.dto.CompanyVerifyBatchResponse;
import com.smartrecruit.job.dto.CompanyVerifyQuotaResponse;
import com.smartrecruit.job.entity.CompanyVerifyCache;
import com.smartrecruit.job.mapper.CompanyVerifyCacheMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 工商主体核验的编排层：缓存 → 核验器 → 落库。
 *
 * <p><b>三条铁律（违反任何一条这个功能就不该上线）：</b>
 * <ol>
 *   <li><b>只有用户主动触发才调 CLI。</b>没有定时任务、没有批量入口、
 *       不在采集流程里核验。{@link #loadCached} 是给列表/详情页读缓存用的，
 *       它<b>不调 CLI</b> —— 否则打开一个页面就烧掉一批额度。</li>
 *   <li><b>有缓存就不查。</b>同一家公司库里可能挂 5 个岗位，
 *       不缓存就是 5 倍额度换同一份数据。落库靠 {@code uk_company_name} 唯一索引保证。</li>
 *   <li><b>匿名名不查。</b>「北京某中型人工智能公司」这类名字工商库必然没有，
 *       本地规则先挡下来，一次网络都不发。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CompanyVerifyService {

    private final CompanyVerifier companyVerifier;
    private final CompanyVerifyCacheMapper cacheMapper;
    private final CompanyVerifyProperties properties;

    // ==================== 单条核验 ====================

    /**
     * 核验一家公司（会消耗额度，除非命中缓存）。
     *
     * @param companyName 库内公司名
     * @param force       true = 忽略缓存重查
     * @return 核验结论，永不为 null，永不抛异常
     */
    public CompanyVerification verify(String companyName, boolean force) {
        if (companyName == null || companyName.isBlank()) {
            return CompanyVerification.unavailable(null, "公司名为空，无法核验。");
        }
        String name = companyName.trim();

        // ① 缓存（约束 5：有缓存则 0 次调用）
        if (!force) {
            CompanyVerification cached = loadCached(name);
            if (!CompanyVerifyConstants.STATUS_UNCHECKED.equals(cached.getStatus())) {
                log.info("公司「{}」命中核验缓存，本次 0 次 CLI 调用", name);
                return cached;
            }
        }

        // ② 本地规则挡下匿名名（约束 4：省额度）
        if (!CompanyNameHeuristics.isVerifiable(name)) {
            CompanyVerification anonymous = CompanyVerification.unavailable(
                    name, CompanyVerifyConstants.NOTE_ANONYMOUS);
            anonymous.setSource(CompanyVerifyConstants.SOURCE_LOCAL_RULE);
            anonymous.setCheckedAt(LocalDateTime.now());
            saveCache(name, anonymous, force);
            return anonymous;
        }

        // ③ 真正调用（核验器契约：永不抛异常）
        CompanyVerification verification = companyVerifier.verify(name);
        if (verification == null) {
            verification = CompanyVerification.unavailable(name, "核验器返回空结果。");
        }
        verification.setCompanyName(name);
        if (verification.getCheckedAt() == null) {
            verification.setCheckedAt(LocalDateTime.now());
        }
        saveCache(name, verification, force);
        return verification;
    }

    /**
     * 只读缓存，<b>不调 CLI、不写库</b>。
     *
     * <p>列表页/详情页用它。返回 {@code UNCHECKED} 表示"还没核验过"，
     * 不是"核验失败" —— 前端据此显示"未核验 / 去官方公示系统核验"。
     */
    public CompanyVerification loadCached(String companyName) {
        if (companyName == null || companyName.isBlank()) {
            return CompanyVerification.unchecked(companyName);
        }
        try {
            CompanyVerifyCache row = selectByName(companyName.trim());
            return row == null ? CompanyVerification.unchecked(companyName) : toVerification(row, true);
        } catch (RuntimeException e) {
            // 缓存表读不到不该让岗位详情页 500：退化成"未核验"
            log.warn("读核验缓存失败，降级为未核验：{}", e.getMessage());
            return CompanyVerification.unchecked(companyName);
        }
    }

    /**
     * 批量读缓存（列表页 / 统计接口用）。<b>只读缓存，一次外部调用都不发。</b>
     *
     * <p><b>为什么必须有这个方法：</b>{@code JobServiceImpl} 里有一条明确的不变量 ——
     * 「列表页看到的等级」和「点进去看到的」必须一致（{@code decorate} 与
     * {@code getJobDetail} 共用 {@code buildContext()} 就是为了这个）。
     * 核验信号如果只接进详情页，同一个岗位就会出现
     * <b>列表显示 L1、点进去变 L3</b> 的自相矛盾。所以列表这条路也得读到缓存。
     *
     * <p><b>为什么按 {@code IN} 批量取而不是循环调 {@link #loadCached}：</b>
     * 一页 20 个岗位如果逐个查就是 20 条 SQL；这里固定 1 条。
     *
     * <p>返回的 map 以<b>传入的原始公司名</b>为键（不是截断后的名字），
     * 调用方直接 {@code map.get(job.getCompanyName())} 即可；
     * 没核验过的公司对应 {@code UNCHECKED}，而评估器对 UNCHECKED 产出零信号 ——
     * 也就是说「没核验」与「没接核验」在评分上完全等价，不会误扣分。
     */
    public Map<String, CompanyVerification> loadCachedBatch(Collection<String> companyNames) {
        if (companyNames == null || companyNames.isEmpty()) {
            return Map.of();
        }
        // 原始名 -> 落库时截断后的名字。查询用后者，返回值用前者，
        // 否则超长公司名会「查得到却取不到」（selectByName 也是这么截的）。
        Map<String, String> originalToStored = new HashMap<>();
        for (String name : companyNames) {
            if (name != null && !name.isBlank()) {
                originalToStored.put(name, CompanyVerifyConstants.fit(
                        name.trim(), CompanyVerifyConstants.COL_COMPANY_NAME));
            }
        }
        if (originalToStored.isEmpty()) {
            return Map.of();
        }

        Map<String, CompanyVerification> byStoredName = new HashMap<>();
        try {
            List<CompanyVerifyCache> rows = cacheMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<CompanyVerifyCache>()
                            .in("company_name", new LinkedHashSet<>(originalToStored.values())));
            for (CompanyVerifyCache row : rows) {
                if (row != null && row.getCompanyName() != null) {
                    byStoredName.put(row.getCompanyName(), toVerification(row, true));
                }
            }
        } catch (RuntimeException e) {
            // 与 loadCached 同一个理由：缓存读不到不能让整个列表页 500。
            // 退化成"全部未核验"，等级回落到不含核验的口径，比报错好。
            log.warn("批量读核验缓存失败，本页按未核验处理：{}", e.getMessage());
        }

        Map<String, CompanyVerification> result = new HashMap<>(originalToStored.size() * 2);
        originalToStored.forEach((original, stored) -> result.put(
                original,
                byStoredName.getOrDefault(stored, CompanyVerification.unchecked(original))));
        return result;
    }

    // ==================== 批量核验 ====================

    /**
     * 批量核验。<b>上限 {@value CompanyVerifyConstants#MAX_BATCH} 家，超限直接 400。</b>
     *
     * <p>为什么超限报错而不是静默截断：用户传 30 家，如果只查 10 家却返回 200，
     * 用户会以为 30 家都查完了。宁可报错让他明确知道上限。
     */
    public CompanyVerifyBatchResponse verifyBatch(List<String> names, boolean force) {
        List<String> requested = names == null ? List.of() : names;
        int limit = properties.getMaxBatch() > 0 ? properties.getMaxBatch() : CompanyVerifyConstants.MAX_BATCH;
        if (requested.size() > limit) {
            throw new CompanyVerifyLimitException(
                    "单次最多核验 " + limit + " 家公司，本次传入 " + requested.size()
                            + " 家。请分批核验（本功能按点击消耗额度，刻意不提供全量核验入口）。");
        }

        // 去重但保持入参顺序：库内同名岗位很多，重复名传进来只会白花额度
        Set<String> unique = new LinkedHashSet<>();
        for (String name : requested) {
            if (name != null && !name.isBlank()) {
                unique.add(name.trim());
            }
        }

        CompanyVerifyBatchResponse response = new CompanyVerifyBatchResponse();
        response.setRequested(requested.size());
        response.setProcessed(unique.size());
        response.setQuotaNote(CompanyVerifyConstants.QUOTA_NOTE);

        long callsBefore = TycCliRunner.cliCallCount();
        int cacheHits = 0;
        int anonymousSkipped = 0;

        for (String name : unique) {
            // 记录"这次到底会不会调 CLI"，用于统计（提前判断，避免事后猜）
            boolean willHitCache = !force
                    && !CompanyVerifyConstants.STATUS_UNCHECKED.equals(loadCached(name).getStatus());
            boolean anonymous = !CompanyNameHeuristics.isVerifiable(name);

            // 匿名名拦截是"省额度"的核心动作，留一行日志 —— 否则事后只能靠响应里的计数
            // 说明它没调 CLI，日志里查无实据。判据 5 要求"不产生任何 CLI 调用"可被审计。
            if (anonymous && !willHitCache) {
                log.info("公司「{}」为匿名化写法，本地规则拦截，本次 0 次 CLI 调用（不消耗额度）", name);
            }

            CompanyVerification verification = verify(name, force);
            response.getResults().add(verification);

            if (willHitCache) {
                cacheHits++;
            } else if (anonymous) {
                anonymousSkipped++;
            }
        }

        long cliCalls = TycCliRunner.cliCallCount() - callsBefore;
        response.setCliCalls(cliCalls);
        response.setCacheHits(cacheHits);
        response.setAnonymousSkipped(anonymousSkipped);
        response.setNote("本次核验 " + unique.size() + " 家：命中缓存 " + cacheHits
                + " 家、匿名名本地拦截 " + anonymousSkipped + " 家，实际调用天眼AI "
                + cliCalls + " 次。");
        log.info("批量核验完成：processed={}, cacheHits={}, anonymousSkipped={}, cliCalls={}",
                unique.size(), cacheHits, anonymousSkipped, cliCalls);
        return response;
    }

    // ==================== 额度说明 ====================

    /** 前端展示用的额度说明。集中一处定义，避免界面文案与后端约束对不上。 */
    public CompanyVerifyQuotaResponse quotaNote() {
        CompanyVerifyQuotaResponse response = new CompanyVerifyQuotaResponse();
        response.setNote(CompanyVerifyConstants.QUOTA_NOTE);
        response.setMaxBatchPerRequest(
                properties.getMaxBatch() > 0 ? properties.getMaxBatch() : CompanyVerifyConstants.MAX_BATCH);
        response.setMaxCallsPerCompany(CompanyVerifyConstants.MAX_CALLS_PER_COMPANY);
        response.setCachedCalls(0);
        response.setOfficialSiteUrl(CompanyVerifyConstants.GSXT_SEARCH_URL);
        response.setOfficialChecklist(CompanyVerifyConstants.GSXT_CHECKLIST);
        // 注意：这里是**纯文本**，不要写 HTML 标签。
        // 前端用插值渲染会转义标签，`<b>x</b>` 会原样显示成字面上的尖括号
        // （2026-09-17 前端联调实测踩到，截图里直接露出来了）。
        // 要强调就用中文引号或「」，别用标签。
        response.setDisclaimer("核验结论来自第三方工商数据（天眼AI），仅反映「主体的登记信息」，"
                + "不代表对具体岗位真伪的判断。本功能不提供全量核验入口，"
                + "也不在采集流程里自动核验。");
        return response;
    }

    // ==================== 缓存读写 ====================

    private CompanyVerifyCache selectByName(String companyName) {
        return cacheMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<CompanyVerifyCache>()
                .eq("company_name", CompanyVerifyConstants.fit(
                        companyName, CompanyVerifyConstants.COL_COMPANY_NAME))
                .last("LIMIT 1"));
    }

    /**
     * 落缓存。
     *
     * <p><b>一个刻意的例外：外部调用失败得到的 UNKNOWN 不落库。</b>
     * 因为 UNKNOWN 的含义是"这次没查到"，不是"这家公司的结论"。
     * 一旦把它写进缓存，等用户下次登录了天眼AI 再点核验，会直接读回那个
     * "未登录"的旧结论 —— 缓存反而变成了永久故障。
     * 只有本地规则得出的 UNKNOWN（匿名名）才落库，因为那个结论不会变。
     */
    private void saveCache(String companyName, CompanyVerification verification, boolean force) {
        String name = CompanyVerifyConstants.fit(companyName, CompanyVerifyConstants.COL_COMPANY_NAME);
        boolean localConclusion = CompanyVerifyConstants.SOURCE_LOCAL_RULE.equals(verification.getSource());
        if (CompanyVerifyConstants.STATUS_UNKNOWN.equals(verification.getStatus()) && !localConclusion) {
            log.info("核验未得出有效结论（{}），不写入缓存，保留下次重试的机会", verification.getStatus());
            return;
        }
        try {
            CompanyVerifyCache row = toRow(name, verification);
            CompanyVerifyCache existing = selectByName(name);
            if (existing == null) {
                cacheMapper.insert(row);
            } else if (force || existing.getCheckedAt() == null
                    || !existing.getStatus().equals(verification.getStatus())) {
                row.setId(existing.getId());
                cacheMapper.updateById(row);
            } else {
                // 结论相同且非强制：只刷新核验时刻，不动其余字段
                CompanyVerifyCache touch = new CompanyVerifyCache();
                touch.setId(existing.getId());
                touch.setCheckedAt(LocalDateTime.now());
                cacheMapper.updateById(touch);
            }
        } catch (RuntimeException e) {
            // 落库失败不影响本次结论的正确性：先告诉用户结果，再记一条日志。
            // 不因为"存不下来"就丢掉"查到了什么"。
            log.warn("核验结果落缓存失败（结论仍然有效）：{}", e.getMessage());
        }
    }

    private CompanyVerifyCache toRow(String companyName, CompanyVerification v) {
        CompanyVerifyCache row = new CompanyVerifyCache();
        row.setCompanyName(companyName);
        row.setMatchedName(CompanyVerifyConstants.fit(v.getMatchedName(), CompanyVerifyConstants.COL_MATCHED_NAME));
        row.setCreditCode(CompanyVerifyConstants.fit(v.getCreditCode(), CompanyVerifyConstants.COL_CREDIT_CODE));
        row.setRegStatus(CompanyVerifyConstants.fit(v.getRegStatus(), CompanyVerifyConstants.COL_REG_STATUS));
        row.setStaffNumRange(CompanyVerifyConstants.fit(v.getStaffNumRange(),
                CompanyVerifyConstants.COL_STAFF_NUM_RANGE));
        row.setBusinessScopeExcerpt(CompanyVerifyConstants.fit(v.getBusinessScopeExcerpt(),
                CompanyVerifyConstants.COL_BUSINESS_SCOPE));
        row.setLegalPerson(CompanyVerifyConstants.fit(v.getLegalPerson(), CompanyVerifyConstants.COL_LEGAL_PERSON));
        row.setEstablishedAt(CompanyVerifyConstants.fit(v.getEstablishedAt(),
                CompanyVerifyConstants.COL_ESTABLISHED_AT));
        row.setRegCapital(CompanyVerifyConstants.fit(v.getRegCapital(), CompanyVerifyConstants.COL_REG_CAPITAL));
        row.setStatus(CompanyVerifyConstants.fit(v.getStatus(), CompanyVerifyConstants.COL_STATUS));
        row.setSource(CompanyVerifyConstants.fit(
                v.getSource() == null ? CompanyVerifyConstants.SOURCE_TYC_CLI : v.getSource(),
                CompanyVerifyConstants.COL_SOURCE));
        row.setCandidateCount(v.getCandidateCount());
        row.setMatchReason(CompanyVerifyConstants.fit(v.getMatchReason(),
                CompanyVerifyConstants.COL_MATCH_REASON));
        row.setStaffingTerms(CompanyVerifyConstants.fit(String.join(",",
                v.getStaffingTerms() == null ? List.<String>of() : v.getStaffingTerms()),
                CompanyVerifyConstants.COL_STAFFING_TERMS));
        row.setNote(CompanyVerifyConstants.fit(v.getNote(), CompanyVerifyConstants.COL_NOTE));
        row.setRawExcerpt(CompanyVerifyConstants.fit(v.getRawExcerpt(), CompanyVerifyConstants.COL_RAW_EXCERPT));
        row.setCheckedAt(v.getCheckedAt() == null ? LocalDateTime.now() : v.getCheckedAt());
        return row;
    }

    private CompanyVerification toVerification(CompanyVerifyCache row, boolean fromCache) {
        CompanyVerification v = new CompanyVerification();
        v.setCompanyName(row.getCompanyName());
        v.setMatchedName(row.getMatchedName());
        v.setCreditCode(row.getCreditCode());
        v.setRegStatus(row.getRegStatus());
        v.setStaffNumRange(row.getStaffNumRange());
        v.setBusinessScopeExcerpt(row.getBusinessScopeExcerpt());
        v.setLegalPerson(row.getLegalPerson());
        v.setEstablishedAt(row.getEstablishedAt());
        v.setRegCapital(row.getRegCapital());
        v.setSource(row.getSource());
        v.setCheckedAt(row.getCheckedAt());
        v.setFromCache(fromCache);
        v.setCandidateCount(row.getCandidateCount() == null ? 0 : row.getCandidateCount());
        v.setAmbiguous(v.getCandidateCount() > 1);
        v.setMatchReason(row.getMatchReason());
        v.setNote(row.getNote());
        v.setRawExcerpt(row.getRawExcerpt());
        if (row.getStaffingTerms() != null && !row.getStaffingTerms().isBlank()) {
            List<String> terms = new ArrayList<>();
            for (String term : row.getStaffingTerms().split(",")) {
                if (!term.isBlank()) {
                    terms.add(term.trim());
                }
            }
            v.setStaffingTerms(terms);
            v.setLicenseEvidence(CompanyVerifyConstants.licenseEvidence(
                    row.getBusinessScopeExcerpt(), terms.get(0)));
        } else {
            v.setStaffingTerms(List.of());
        }
        // setStatus 放最后：它同时写 statusLabel，且要在 staffingLicense 之后
        v.setStatus(row.getStatus());
        v.setNameMismatch(!CompanyNameHeuristics.looksLikeSameCompany(row.getCompanyName(), row.getMatchedName()));
        return v;
    }
}
