package com.smartrecruit.job.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.company.CompanyVerifyService;
import com.smartrecruit.job.credibility.CredibilityPersistenceService;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import com.smartrecruit.job.mapper.NotificationMapper;
import com.smartrecruit.job.mapper.SkillTagMapper;
import com.smartrecruit.job.mapper.SpiderLogMapper;
import com.smartrecruit.job.mapper.TitleFilterRuleMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T219 单元测试：管理端默认列表的 count 缓存决策。
 *
 * <p>不连数据库、不连 Redis：把 mapper / cache 桩掉，只断言新逻辑本身——
 * ① 缓存命中时确实关掉 MP 的 searchCount（省掉 1.3s 的全表 count）；
 * ② 未命中时写入 60s TTL；③ 任何筛选都不碰缓存。
 * 真实延迟与 total/id 一致性在验收脚本里用运行中的服务比对。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class T219AdminCountCacheTest {

    @Mock
    private JobMapper jobMapper;
    @Mock
    private JobCacheService jobCache;
    @Mock
    private JobSkillMapper jobSkillMapper;
    @Mock
    private SkillTagMapper skillTagMapper;
    @Mock
    private SpiderLogMapper spiderLogMapper;
    @Mock
    private CompanyVerifyService companyVerifyService;
    @Mock
    private NotificationMapper notificationMapper;
    @Mock
    private CredibilityPersistenceService credibilityPersistence;
    @Mock
    private TitleFilterRuleMapper titleFilterRuleMapper;

    @InjectMocks
    private JobServiceImpl service;

    @BeforeEach
    void setUp() {
        // 模拟 MyBatis-Plus 分页插件的真实行为：只有 searchCount()==true 才覆写 total。
        when(jobMapper.selectPage(any(), any())).thenAnswer(inv -> {
            Page<?> page = inv.getArgument(0);
            if (page.searchCount()) {
                page.setTotal(1968L);
            }
            return page;
        });
    }

    private static JobQueryRequest defaultReq() {
        JobQueryRequest req = new JobQueryRequest();
        req.setPage(1);
        req.setSize(10);
        return req;
    }

    @Test
    @DisplayName("T219-1 无筛选 + 缓存命中 → 关闭 searchCount，total 仍为缓存值")
    void defaultQueryCacheHitSkipsCount() {
        when(jobCache.get(JobCacheService.K_ADMIN_DEFAULT_COUNT, Long.class))
                .thenReturn(Long.valueOf(1968));

        IPage<Job> out = service.adminList(defaultReq());

        ArgumentCaptor<Page> cap = ArgumentCaptor.forClass(Page.class);
        verify(jobMapper).selectPage(cap.capture(), any());
        assertFalse(cap.getValue().searchCount(), "命中后必须关掉 count，否则 1.3s 照付");
        assertEquals(1968L, out.getTotal(), "total 口径必须与缓存前一致");
        verify(jobCache, never()).set(anyString(), any(), any());
    }

    @Test
    @DisplayName("T219-2 无筛选 + 未命中 → 正常 count，写 60 秒 TTL")
    void defaultQueryCacheMissWritesTtl() {
        when(jobCache.get(JobCacheService.K_ADMIN_DEFAULT_COUNT, Long.class)).thenReturn(null);

        IPage<Job> out = service.adminList(defaultReq());

        ArgumentCaptor<Page> cap = ArgumentCaptor.forClass(Page.class);
        verify(jobMapper).selectPage(cap.capture(), any());
        assertTrue(cap.getValue().searchCount(), "未命中时不得关掉 count");
        assertEquals(1968L, out.getTotal());
        verify(jobCache).set(eq(JobCacheService.K_ADMIN_DEFAULT_COUNT),
                eq(Long.valueOf(1968)), eq(Duration.ofSeconds(60)));
    }

    @Test
    @DisplayName("T219-3 keyword + status 筛选 → 完全不读写缓存")
    void filteredQueryNeverTouchesCache() {
        JobQueryRequest req = defaultReq();
        req.setKeyword("Java");
        req.setStatus(1);

        service.adminList(req);

        verify(jobCache, never()).get(anyString(), any(Class.class));
        verify(jobCache, never()).set(anyString(), any(), any());
        ArgumentCaptor<Page> cap = ArgumentCaptor.forClass(Page.class);
        verify(jobMapper).selectPage(cap.capture(), any());
        assertTrue(cap.getValue().searchCount(), "筛选查询必须照常回源算 count");
    }

    @Test
    @DisplayName("T219-4 source / hasReport / sortBy 任一筛选 → 不缓存")
    void otherFiltersNeverTouchCache() {
        for (JobQueryRequest req : new JobQueryRequest[]{
                withSource(), withHasReport(), withSortBy()}) {
            service.adminList(req);
        }

        verify(jobCache, never()).get(anyString(), any(Class.class));
        verify(jobCache, never()).set(anyString(), any(), any());
    }

    private static JobQueryRequest withSource() {
        JobQueryRequest req = defaultReq();
        req.setSource("user_submit");
        return req;
    }

    private static JobQueryRequest withHasReport() {
        JobQueryRequest req = defaultReq();
        req.setHasReport(true);
        return req;
    }

    private static JobQueryRequest withSortBy() {
        JobQueryRequest req = defaultReq();
        req.setSortBy("reportCount");
        return req;
    }
}
