package com.smartrecruit.job.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.job.budget.CrawlBudgetService;
import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.company.CompanyVerifyService;
import com.smartrecruit.job.company.CompanyVerification;
import com.smartrecruit.job.credibility.CredibilityContext;
import com.smartrecruit.job.credibility.CredibilityPersistenceService;
import com.smartrecruit.job.dto.JobListPageVO;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.mapper.JobMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T146 单元测试：credibilityLevel 下推开关 + 列表缓存 key 区分度 / TTL / 命中。
 *
 * <p>不连数据库：用 mock 把 mapper / 缓存 / 可信度落库桩掉，只断言「新逻辑」本身——
 * 下推决策、缓存键唯一性、TTL 传参、命中后不再回源。
 * 真正的「改前/改后延迟对比」与「下推结果逐条等价」在验收里用真库 + 脚本比对（见交付报告）。
 */
@ExtendWith(MockitoExtension.class)
// 共用 setUp 里有一批「只有部分用例用到」的桩（Redis 读写、可信度落库），
// 严格模式会对没消费到它们的用例抛 UnnecessaryStubbing —— 这里按宽松处理。
@MockitoSettings(strictness = Strictness.LENIENT)
class T146ListOptTest {

    /**
     * T147：回填提交前会先「预占」每日页数额度。
     *
     * <p>这里给个 mock（返回 null = 没有预占）：本类验的是回填本身的编排与判据，
     * 不该因为额度服务的真实实现而变慢/连库。**这不是把额度关掉** ——
     * 额度自身的规则由 {@code CrawlBudgetT147Test} 与真库并发用例单独覆盖。
     */
    @Mock
    private CrawlBudgetService crawlBudgetService;

    @Mock
    private JobMapper jobMapper;
    @Mock
    private JobCacheService jobCache;
    @Mock
    private CredibilityPersistenceService credibilityPersistence;
    @Mock
    private CompanyVerifyService companyVerifyService;
    // 其余 final 依赖在 searchJobs 路径里用不到，mock 占位即可。
    @Mock
    private com.smartrecruit.job.mapper.JobSkillMapper jobSkillMapper;
    @Mock
    private com.smartrecruit.job.mapper.SkillTagMapper skillTagMapper;
    @Mock
    private com.smartrecruit.job.mapper.SpiderLogMapper spiderLogMapper;
    @Mock
    private com.smartrecruit.job.mapper.NotificationMapper notificationMapper;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 真实实现的缓存键构造器：key 区分度必须测「真的拼出来的串」，
     * 而 {@code jobCache} 是 mock（{@code listCacheKey} 会返回 null，测不出任何东西）。
     * {@code listCacheKey} 不碰 Redis，因此 redis 传 null 是安全的。
     */
    private final JobCacheService keyBuilder = new JobCacheService(null, new ObjectMapper());

    @org.mockito.InjectMocks
    private JobServiceImpl service;

    /** 模拟 Redis：用本地 Map 承接 set，get 命中返回。 */
    private final Map<String, Object> fakeRedis = new HashMap<>();

    @BeforeEach
    void setUp() {
        // TTL / 开关默认值（个别用例再覆盖）
        ReflectionTestUtils.setField(service, "credibilityPushdownEnabled", true);
        ReflectionTestUtils.setField(service, "listCacheTtlSeconds", 45);

        when(jobCache.poolVersion()).thenReturn("1");
        // 让 service 走「真实拼键 + 桩 Redis」的路径，否则 searchJobs 里拿到的 key 恒为 null。
        when(jobCache.listCacheKey(any(), any())).thenAnswer(
                inv -> keyBuilder.listCacheKey(inv.getArgument(0), inv.getArgument(1)));
        when(jobCache.get(anyString(), eq(JobListPageVO.class))).thenAnswer(
                inv -> fakeRedis.get(inv.getArgument(0)));
        doAnswer(inv -> {
            fakeRedis.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(jobCache).set(anyString(), any(), any());

        // 可信度落库：列表路径 needSignals=false，桩成「已命中、不再重算」，顺手保证等级有值。
        when(credibilityPersistence.buildContextForRead())
                .thenReturn(CredibilityContext.of(List.of(), List.of(), List.of()));
        // 注意：actual 的第 3 个参数可能是 null（loadCachedBatch 返回空 map），
        // 必须用 any()（no-arg，匹配 null）而不是 any(Class)（Mockito 2+ 不匹配 null）。
        when(credibilityPersistence.fillFromCacheOrCompute(any(), any(), any(), eq(false))).thenAnswer(inv -> {
            Job j = inv.getArgument(0);
            if (j.getCredibilityLevel() == null) {
                j.setCredibilityLevel("L1");
            }
            return true;
        });
        when(companyVerifyService.loadCachedBatch(anyList())).thenReturn(Collections.emptyMap());
    }

    // ==================== 1. 下推决策（开关 true/false / employerType / 两者都带） ====================

    @Test
    @DisplayName("T146-决策1 开关开 + 只带 credibilityLevel → 下推=true")
    void pushdownOnWhenOnlyCredibility() {
        JobQueryRequest req = reqWith("L1", null);
        assertTrue(service.resolveCredibilityPushdown(req));
    }

    @Test
    @DisplayName("T146-决策2 开关关 + 只带 credibilityLevel → 下推=false（退回内存过滤）")
    void pushdownOffWhenSwitchDisabled() {
        ReflectionTestUtils.setField(service, "credibilityPushdownEnabled", false);
        JobQueryRequest req = reqWith("L1", null);
        org.junit.jupiter.api.Assertions.assertFalse(service.resolveCredibilityPushdown(req));
    }

    @Test
    @DisplayName("T146-决策3 只带 employerType（没列）→ 下推=false，保持内存分支")
    void noPushdownWhenOnlyEmployerType() {
        JobQueryRequest req = reqWith(null, "企业直招");
        org.junit.jupiter.api.Assertions.assertFalse(service.resolveCredibilityPushdown(req));
    }

    @Test
    @DisplayName("T146-决策4 两者都带 → 下推=false（保持内存分支，只取必要列）")
    void noPushdownWhenBothPresent() {
        JobQueryRequest req = reqWith("L1", "企业直招");
        org.junit.jupiter.api.Assertions.assertFalse(service.resolveCredibilityPushdown(req));
    }

    @Test
    @DisplayName("T146-决策5 都不带 → 下推=false")
    void noPushdownWhenNeither() {
        JobQueryRequest req = reqWith(null, null);
        org.junit.jupiter.api.Assertions.assertFalse(service.resolveCredibilityPushdown(req));
    }

    // ==================== 2. 缓存 key 区分度 ====================

    @Test
    @DisplayName("T146-KEY1 不同入参 → 不同 key（page / size / 筛选 / dedupe / credibilityLevel 任一不同都换键）")
    void cacheKeyDistinctByParams() {
        String pv = "1";
        String base = keyBuilder.listCacheKey(reqWith(null, null), pv);

        assertNotEquals(base, keyBuilder.listCacheKey(withPage(2), pv), "换 page 必须换键");
        assertNotEquals(base, keyBuilder.listCacheKey(withSize(50), pv), "换 size 必须换键");
        assertNotEquals(base, keyBuilder.listCacheKey(reqWith("L1", null), pv), "换 credibilityLevel 必须换键");
        assertNotEquals(base, keyBuilder.listCacheKey(reqWith(null, "企业直招"), pv), "换 employerType 必须换键");
        assertNotEquals(base, keyBuilder.listCacheKey(withDedupe(false), pv), "换 dedupe 必须换键");
        assertNotEquals(base, keyBuilder.listCacheKey(withKeyword("Java"), pv), "换 keyword 必须换键");
    }

    @Test
    @DisplayName("T146-KEY2 同一请求 + 不同 poolVersion → 不同 key（入库即失效）")
    void cacheKeyDistinctByPoolVersion() {
        JobQueryRequest req = reqWith(null, null);
        String k1 = keyBuilder.listCacheKey(req, "1");
        String k2 = keyBuilder.listCacheKey(req, "2");
        assertNotEquals(k1, k2, "poolVersion 变化必须换键");
        assertTrue(k1.contains("\"pv\":\"1\""), "key 里要带 poolVersion");
    }

    @Test
    @DisplayName("T146-KEY3 同一请求 + 同一 poolVersion → 相同 key（可命中）")
    void cacheKeyStableForSameInput() {
        JobQueryRequest req = reqWith("L1", null);
        assertEquals(keyBuilder.listCacheKey(req, "7"), keyBuilder.listCacheKey(req, "7"));
    }

    @Test
    @DisplayName("T146-KEY4 page/size 不传与传默认值 → 同一个 key（语义相同必须共键）")
    void cacheKeyNormalizesPagingDefaults() {
        JobQueryRequest absent = new JobQueryRequest();
        JobQueryRequest explicit = new JobQueryRequest();
        explicit.setPage(1);
        explicit.setSize(10);
        assertEquals(keyBuilder.listCacheKey(absent, "3"), keyBuilder.listCacheKey(explicit, "3"),
                "不传 page/size 与显式传 1/10 结果相同，必须共用缓存键");
    }

    // ==================== 3. 端到端：开关开 + 只带 credibilityLevel + 缓存命中 ====================

    @Test
    @DisplayName("T146-END2 开关开：selectAggRows 带 credibility 过滤；第 2 次命中不再回源；TTL 传参正确")
    void pushdownAppliedAndCacheHit() {
        ReflectionTestUtils.setField(service, "credibilityPushdownEnabled", true);
        JobQueryRequest req = reqWith("L1", null);
        stubAggRowsAndList();

        JobListPageVO first = service.searchJobs(req);
        assertNotNull(first);

        // 第 2 次相同请求（poolVersion 不变）→ 命中，mapper 只被调一次
        JobListPageVO second = service.searchJobs(req);
        assertNotNull(second);

        // 下推：selectAggRows 必须带上等级过滤
        ArgumentCaptor<String> levelCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Boolean> flagCap = ArgumentCaptor.forClass(Boolean.class);
        // T149：末尾多了 salaryNumeric 开关参数（薪资筛选走数值列）；
        // T160：又多了 salaryOverlap（区间重叠判定，默认 false）。两者都不影响这里的断言。
        verify(jobMapper, times(1)).selectAggRows(any(), any(), any(), any(), any(), any(),
                any(), any(), any(), levelCap.capture(), flagCap.capture(), anyBoolean(), anyBoolean(), any(), any(), any(), any());
        assertEquals("L1", levelCap.getValue());
        assertEquals(Boolean.TRUE, flagCap.getValue());

        // 缓存：第二次不该再查 mapper
        verify(jobMapper, times(1)).selectAggRows(any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), anyBoolean(), anyBoolean(), anyBoolean(), any(), any(), any(), any());

        // TTL 传参：set 必须带上 45s
        ArgumentCaptor<Duration> ttlCap = ArgumentCaptor.forClass(Duration.class);
        verify(jobCache, times(1)).set(anyString(), any(), ttlCap.capture());
        assertEquals(Duration.ofSeconds(45), ttlCap.getValue());
    }

    @Test
    @DisplayName("T146-END3 开关关 + 只带 credibilityLevel：走内存分支（selectAllMatching），不下推")
    void switchOffKeepsMemoryPath() {
        ReflectionTestUtils.setField(service, "credibilityPushdownEnabled", false);
        JobQueryRequest req = reqWith("L1", null);
        stubAllMatching();

        JobListPageVO result = service.searchJobs(req);
        assertNotNull(result);

        // 内存分支：走 selectAllMatching（不下推，filter=false）
        verify(jobMapper, times(1)).selectAllMatching(any(), any(), any(), any(), any(), any(),
                any(), any(), any(), eq((String) null), eq(false), anyBoolean(), anyBoolean(), any(), any(), any(), any());
        // 不下推：selectAggRows 不应被带过滤地调用
        verify(jobMapper, never()).selectAggRows(any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), eq(true), anyBoolean(), anyBoolean(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("T146-END4 poolVersion 变化 → 旧键失效，重新回源")
    void poolVersionBumpInvalidates() {
        ReflectionTestUtils.setField(service, "credibilityPushdownEnabled", true);
        JobQueryRequest req = reqWith("L1", null);
        stubAggRowsAndList();

        service.searchJobs(req);                       // pv=1 → miss → set
        when(jobCache.poolVersion()).thenReturn("2");  // 入库，版本号++
        service.searchJobs(req);                       // 新键 → miss → 再次回源

        // 同一个请求在版本变化后查了两次 mapper（第一次 pv=1，第二次 pv=2）
        verify(jobMapper, times(2)).selectAggRows(any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), anyBoolean(), anyBoolean(), anyBoolean(), any(), any(), any(), any());
    }

    // ==================== 辅助 ====================

    private JobQueryRequest reqWith(String credibilityLevel, String employerType) {
        JobQueryRequest r = new JobQueryRequest();
        r.setPage(1);
        r.setSize(20);
        r.setCredibilityLevel(credibilityLevel);
        r.setEmployerType(employerType);
        return r;
    }

    private JobQueryRequest withPage(int page) {
        JobQueryRequest r = reqWith(null, null);
        r.setPage(page);
        return r;
    }

    private JobQueryRequest withSize(int size) {
        JobQueryRequest r = reqWith(null, null);
        r.setSize(size);
        return r;
    }

    private JobQueryRequest withDedupe(boolean dedupe) {
        JobQueryRequest r = reqWith(null, null);
        r.setDedupe(dedupe);
        return r;
    }

    private JobQueryRequest withKeyword(String keyword) {
        JobQueryRequest r = reqWith(null, null);
        r.setKeyword(keyword);
        return r;
    }

    private void stubAggRowsAndList() {
        List<Job> jobs = List.of(
                job(101L, "boss", "Java开发", "公司A", "北京"),
                job(102L, "boss", "Python开发", "公司B", "上海"),
                job(103L, "zhilian", "测试工程师", "公司C", "广州"));
        when(jobMapper.selectAggRows(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean(), anyBoolean(), anyBoolean(), any(), any(), any(), any()))
                .thenReturn(jobs);
        when(jobMapper.selectListByIds(anyList())).thenReturn(jobs);
    }

    private void stubAllMatching() {
        List<Job> jobs = List.of(
                job(101L, "boss", "Java开发", "公司A", "北京"),
                job(102L, "boss", "Python开发", "公司B", "上海"),
                job(103L, "zhilian", "测试工程师", "公司C", "广州"));
        when(jobMapper.selectAllMatching(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean(), anyBoolean(), anyBoolean(), any(), any(), any(), any()))
                .thenReturn(jobs);
    }

    private Job job(Long id, String source, String title, String companyName, String city) {
        Job j = new Job();
        j.setId(id);
        j.setSource(source);
        j.setTitle(title);
        j.setCompanyName(companyName);
        j.setCity(city);
        j.setDescription("岗位职责");
        j.setIndustry("互联网");
        j.setStatus(1);
        j.setCredibilityLevel("L1");
        j.setCredibilityComputedAt(LocalDateTime.now());
        j.setPublishedAt(LocalDateTime.now());
        j.setCreatedAt(LocalDateTime.now());
        j.setLastSeenAt(LocalDateTime.now());
        return j;
    }
}
