package com.smartrecruit.match.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.match.client.CollectorApplyClient;
import com.smartrecruit.match.client.CollectorJobItem;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.mapper.ApplyQueueMapper;
import com.smartrecruit.match.mapper.ScoringDataMapper;
import com.smartrecruit.match.scoring.model.ResumeSkillRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.smartrecruit.match.service.ApplyBatchService.Platform.BOSS;
import static com.smartrecruit.match.service.ApplyBatchService.Platform.LIEPIN;
import static com.smartrecruit.match.service.ApplyBatchService.Platform.ZHILIAN;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ApplyBatchServiceTest {

    private static final long USER = 17L;
    private static final long RESUME = 42L;
    private final ApplyQueueMapper resumes = mock(ApplyQueueMapper.class);
    private final ScoringDataMapper skills = mock(ScoringDataMapper.class);
    private final CollectorApplyClient collector = mock(CollectorApplyClient.class);
    private ApplyBatchService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        Map<String, String> records = new ConcurrentHashMap<>();
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenAnswer(call -> records.get(call.getArgument(0)));
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenAnswer(call ->
                records.putIfAbsent(call.getArgument(0), call.getArgument(1)) == null);
        when(resumes.selectOwnedResume(USER, RESUME)).thenReturn(resume(3));
        ResumeSkillRow java = new ResumeSkillRow();
        java.setSkillName("Java");
        when(skills.selectResumeSkills(RESUME)).thenReturn(List.of(java));
        service = new ApplyBatchService(resumes, skills, collector, redis, new ObjectMapper().findAndRegisterModules());
    }

    @Test
    void queriesTheChosenPlatformWithSelectedResumeAndConditions() {
        var query = new CollectorApplyClient.SearchQuery("liepin", "Java", "长沙", "10-20K", "应届", "大专", 10);
        CollectorJobItem matching = job("Java 开发", "https://www.liepin.com/job/1234.shtml?from=search");
        CollectorJobItem outsideFilters = job("薪资不匹配", "https://www.liepin.com/job/3456.shtml");
        outsideFilters.setFilterMismatch(List.of("薪资不匹配"));
        when(collector.search(query)).thenReturn(List.of(matching, matching, outsideFilters));

        var run = service.start(USER, criteria());
        var results = service.searchPlatform(USER, run.id(), LIEPIN);

        assertEquals(RESUME, run.resume().id());
        assertEquals(3, run.resume().version());
        assertEquals("后端版.pdf", run.resume().name());
        assertEquals(1, results.excluded());
        var row = results.candidates().get(0);
        assertEquals(1, results.candidates().size());
        assertEquals(List.of("Java"), row.hitSkills());
        assertEquals(List.of("MySQL"), row.missSkills());
        assertEquals("https://www.liepin.com/job/1234.shtml", row.jobUrl());
        assertEquals(results, service.searchPlatform(USER, run.id(), LIEPIN));
        verify(collector).search(query);
        verify(resumes, never()).selectLatestResumeByUserId(anyLong());
    }

    @Test
    void confirmedListUsesOnlyChosenCandidatesAndCanBeReloaded() {
        when(collector.search(any(CollectorApplyClient.SearchQuery.class))).thenReturn(List.of(
                job("已选岗位", "https://www.zhipin.com/job_detail/job12345.html"),
                job("未选岗位", "https://www.zhipin.com/job_detail/job23456.html")));
        UUID id = service.start(USER, criteria()).id();
        var rows = service.searchPlatform(USER, id, BOSS).candidates();
        var first = new ApplyBatchService.Selection(BOSS, rows.get(0).id());
        var later = new ApplyBatchService.Selection(BOSS, rows.get(1).id());
        var confirmed = service.confirm(USER, id, List.of(first));

        assertEquals(1, confirmed.jobs().size());
        assertEquals("已选岗位", confirmed.jobs().get(0).title());
        assertEquals("PLATFORM_REQUIRED", confirmed.jobs().get(0).status().name());
        assertEquals(confirmed, service.getConfirmed(USER, id));
        assertEquals(confirmed, service.confirm(USER, id, List.of(first)));
        assertThrows(IllegalArgumentException.class, () -> service.confirm(USER, id, List.of(later)));
        assertThrows(IllegalArgumentException.class, () -> service.getConfirmed(USER + 1, id));
    }

    @Test
    void rejectsChangedResumeAndForgedCandidateBeforeConfirmation() {
        when(collector.search(any(CollectorApplyClient.SearchQuery.class))).thenReturn(List.of(
                job("候选岗位", "https://www.zhipin.com/job_detail/job12345.html")));
        UUID id = service.start(USER, criteria()).id();
        var candidate = service.searchPlatform(USER, id, BOSS).candidates().get(0);

        assertThrows(IllegalArgumentException.class, () -> service.confirm(USER, id, List.of(
                new ApplyBatchService.Selection(BOSS, "forged"))));
        assertThrows(IllegalArgumentException.class, () -> service.searchPlatform(USER + 1, id, BOSS));
        when(resumes.selectOwnedResume(USER, RESUME)).thenReturn(resume(4));
        assertThrows(IllegalArgumentException.class, () -> service.confirm(USER, id, List.of(
                new ApplyBatchService.Selection(BOSS, candidate.id()))));
    }

    @Test
    void keepsOtherResultsWhenOnePlatformFailsAndRejectsUnverifiedLinks() {
        when(collector.search(argThat(query -> query != null && query.platform().equals("zhilian"))))
                .thenThrow(new CollectorApplyClient.SearchFailure("平台要求暂停", false, null));
        when(collector.search(argThat(query -> query != null && query.platform().equals("zhipin"))))
                .thenReturn(List.of(job("缺真实链接", "https://zhipin.com.example.test/job_detail/job12345.html")));
        UUID id = service.start(USER, criteria()).id();
        var failed = service.searchPlatform(USER, id, ZHILIAN);
        assertEquals("平台要求暂停", failed.error());
        assertFalse(failed.retryable());
        assertEquals(failed, service.searchPlatform(USER, id, ZHILIAN));
        verify(collector).search(argThat(query -> query != null && query.platform().equals("zhilian")));
        var candidate = service.searchPlatform(USER, id, BOSS).candidates().get(0);
        assertNull(candidate.jobUrl());
        var result = service.confirm(USER, id, List.of(new ApplyBatchService.Selection(BOSS, candidate.id())));
        assertEquals("LINK_UNAVAILABLE", result.jobs().get(0).status().name());
    }

    @Test
    void freezesScoringInputsAndRejectsChangedSkillsEvenWhenVersionAndTimestampMatch() {
        when(collector.search(any(CollectorApplyClient.SearchQuery.class))).thenReturn(
                List.of(job("简历技能测试", "https://www.zhipin.com/job_detail/useResume.html")));
        UUID id = service.start(USER, criteria()).id();
        ResumeSkillRow changed = new ResumeSkillRow();
        changed.setSkillName("MySQL");
        when(skills.selectResumeSkills(RESUME)).thenReturn(List.of(changed));

        var row = service.searchPlatform(USER, id, BOSS).candidates().get(0);
        assertEquals(List.of("Java"), row.hitSkills());
        assertThrows(IllegalArgumentException.class,
                () -> service.confirm(USER, id, List.of(new ApplyBatchService.Selection(BOSS, row.id()))));
    }

    @Test
    void onlyOneRequestReachesTheCollectorForAnInFlightPlatform() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        when(collector.search(any(CollectorApplyClient.SearchQuery.class))).thenAnswer(call -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
            }
            return List.of(job("并发测试", "https://www.zhipin.com/job_detail/flights.html"));
        });
        UUID id = service.start(USER, criteria()).id();
        var first = CompletableFuture.supplyAsync(() -> service.searchPlatform(USER, id, BOSS));
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, () -> service.searchPlatform(USER, id, BOSS));
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
        }
        assertEquals(1, first.get(5, TimeUnit.SECONDS).candidates().size());
    }

    @Test
    void appliesMonthlySalaryFilterAndKeepsValidPlatformPostingLinks() {
        var lowPay = job("低于范围", "http://jobs.zhaopin.com/CC1234J5678.htm");
        lowPay.setSalary("3000-6000元");
        var validPay = job("符合范围", "http://jobs.zhaopin.com/CC1234J7890.htm");
        validPay.setSalary("12000-16000元");
        var experienced = job("需多年经验", "http://jobs.zhaopin.com/CC1234J98765.htm");
        experienced.setSalary("13000-17000元");
        experienced.setExperience("3-5年");
        when(collector.search(argThat(q -> q != null && q.platform().equals("zhilian"))))
                .thenReturn(List.of(lowPay, validPay, experienced));
        when(collector.search(argThat(q -> q != null && q.platform().equals("liepin"))))
                .thenReturn(List.of(job("猎聘岗位", "https://www.liepin.com/a/12345.shtml?from=feed")));
        var input = new ApplyBatchService.Criteria(RESUME, "Java", "长沙", "10-20K", "应届", "大专", 1,
                List.of(ZHILIAN, LIEPIN));
        UUID id = service.start(USER, input).id();

        var zhilian = service.searchPlatform(USER, id, ZHILIAN);
        assertEquals(2, zhilian.excluded());
        assertEquals(List.of("符合范围"), zhilian.candidates().stream().map(ApplyBatchService.Candidate::title).toList());
        assertEquals("https://jobs.zhaopin.com/CC1234J7890.htm", zhilian.candidates().get(0).jobUrl());
        assertEquals("https://www.liepin.com/a/12345.shtml",
                service.searchPlatform(USER, id, LIEPIN).candidates().get(0).jobUrl());
    }

    private static ApplyBatchService.Criteria criteria() {
        return new ApplyBatchService.Criteria(RESUME, "Java", "长沙", "10-20K", "应届", "大专", 10,
                List.of(BOSS, ZHILIAN, LIEPIN));
    }

    private static ResumeDTO resume(int version) {
        var resume = new ResumeDTO();
        resume.setId(RESUME);
        resume.setUserId(USER);
        resume.setVersion(version);
        resume.setFileUrl("D:/fixtures/后端版.pdf");
        resume.setUpdatedAt(LocalDateTime.of(2026, 11, 30, 15, 0));
        return resume;
    }

    private static CollectorJobItem job(String title, String url) {
        var job = new CollectorJobItem();
        job.setTitle(title);
        job.setCompany("示例科技");
        job.setCity("长沙");
        job.setSalary("10-15K");
        job.setSourceUrl(url);
        job.setSkills(List.of("Java", "MySQL"));
        return job;
    }
}
