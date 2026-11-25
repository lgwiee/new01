package com.smartrecruit.job.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminListCountTest {

    @Mock private JobMapper jobMapper;
    @Mock private JobSkillMapper jobSkillMapper;
    @Mock private JobCacheService jobCache;
    @InjectMocks private JobServiceImpl service;

    @Test
    void defaultListTotalReflectsADeletedJobImmediately() {
        AtomicLong storedCount = new AtomicLong(2);
        lenient().when(jobCache.get(anyString(), eq(Long.class))).thenReturn(2L);
        when(jobMapper.selectPage(any(), any())).thenAnswer(invocation -> {
            Page<?> page = invocation.getArgument(0);
            if (page.searchCount()) {
                page.setTotal(storedCount.get());
            }
            return page;
        });
        Job job = new Job();
        job.setId(9L);
        when(jobMapper.selectById(9L)).thenReturn(job);
        when(jobMapper.deleteById(9L)).thenAnswer(invocation -> {
            storedCount.decrementAndGet();
            return 1;
        });

        JobQueryRequest query = new JobQueryRequest();
        query.setPage(1);
        query.setSize(10);
        assertEquals(2L, service.adminList(query).getTotal());
        service.deleteJob(9L);
        assertEquals(1L, service.adminList(query).getTotal());
    }
}
