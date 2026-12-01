package com.smartrecruit.match.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.job.SearchJobIngestBatch;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.client.CollectorApplyClient;
import com.smartrecruit.match.client.CollectorJobItem;
import com.smartrecruit.match.feign.SearchJobIngestClient;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.mapper.ApplyQueueMapper;
import com.smartrecruit.match.mapper.ScoringDataMapper;
import com.smartrecruit.match.scoring.model.ResumeSkillRow;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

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

import static com.smartrecruit.match.service.ApplyBatchService.FilterField.CITY;
import static com.smartrecruit.match.service.ApplyBatchService.FilterField.EDUCATION;
import static com.smartrecruit.match.service.ApplyBatchService.FilterField.KEYWORD;
import static com.smartrecruit.match.service.ApplyBatchService.FilterField.SALARY;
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
    private final SearchJobIngestClient importer = mock(SearchJobIngestClient.class);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final Map<String, String> records = new ConcurrentHashMap<>();
    private ApplyBatchService service;

    @BeforeAll
    static void initSignatureKey() {
        JwtUtils.init("apply-search-test-key-for-signing-fixtures", 1000L);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenAnswer(call -> records.get(call.getArgument(0)));
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenAnswer(call ->
                records.putIfAbsent(call.getArgument(0), call.getArgument(1)) == null);
        doAnswer(call -> {
            records.put(call.getArgument(0), call.getArgument(1));
            return null;
        }).when(values).set(anyString(), anyString(), any(Duration.class));
        when(redis.delete(anyString())).thenAnswer(call -> records.remove(call.getArgument(0)) != null);
        when(redis.execute(any(RedisScript.class), anyList(), anyString())).thenAnswer(call -> {
            List<String> keys = call.getArgument(1);
            return records.remove(keys.get(0), call.getArgument(2)) ? 1L : 0L;
        });
        when(resumes.selectOwnedResume(USER, RESUME)).thenReturn(resume(3));
        ResumeSkillRow java = new ResumeSkillRow();
        java.setSkillName("Java");
        when(skills.selectResumeSkills(RESUME)).thenReturn(List.of(java));
        when(importer.ingest(anyString(), any(byte[].class))).thenAnswer(call -> {
            var batch = json.readValue(call.getArgument(1, byte[].class), SearchJobIngestBatch.class);
            return Result.success(new SearchJobIngestBatch.Receipt(batch.jobs().size(), 0, 0, 0, 0));
        });
        service = new ApplyBatchService(resumes, skills, collector, importer, redis, json);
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
        assertEquals(List.of(new ApplyBatchService.ExclusionReason(SALARY, "薪资不匹配")),
                results.exclusions().get(0).reasons());
        var row = results.candidates().get(0);
        assertEquals(1, results.candidates().size());
        assertEquals(List.of("Java"), row.hitSkills());
        assertEquals(List.of("MySQL"), row.missSkills());
        assertEquals("https://www.liepin.com/job/1234.shtml", row.jobUrl());
        assertEquals(results, service.searchPlatform(USER, run.id(), LIEPIN));
        verify(collector).search(query);
        verify(importer).ingest(anyString(), any(byte[].class));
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

    @Test
    void filtersIrrelevantTitlesEvenWhenCityAndSalaryMatch() {
        var stock = job("股票/期货操盘手", "https://www.zhipin.com/job_detail/stock1234.html");
        stock.setSkills(List.of("交易"));
        stock.setCity("广州");
        stock.setSalary("2-3K");
        var javascript = job("JavaScript 开发", "https://www.zhipin.com/job_detail/front1234.html");
        javascript.setSkills(List.of("JavaScript"));
        javascript.setCity("广州");
        javascript.setSalary("2-3K");
        var intern = job("java实习生", "https://www.zhipin.com/job_detail/java1234.html");
        intern.setSkills(List.of());
        intern.setCity("广州");
        intern.setSalary("2-3K");
        var backend = job("后端开发实习生", "https://www.zhipin.com/job_detail/backend1234.html");
        backend.setCity("广州");
        backend.setSalary("130-150元/天");
        var trainer = job("Java开发培训讲师", "https://www.zhipin.com/job_detail/train1234.html");
        trainer.setCity("广州");
        trainer.setSalary("3-5K");
        var versioned = job("Java17 后端开发", "https://www.zhipin.com/job_detail/ver12345.html");
        versioned.setCity("广州");
        versioned.setSalary("3-5K");
        versioned.setSkills(List.of());
        var sales = job("Java Sales Manager", "https://www.zhipin.com/job_detail/sales123.html");
        sales.setCity("广州");
        sales.setSalary("3-5K");
        var developer = job("Java Developer", "https://www.zhipin.com/job_detail/dev12345.html");
        developer.setCity("广州");
        developer.setSalary("3-5K");
        developer.setSkills(List.of());
        when(collector.search(any(CollectorApplyClient.SearchQuery.class)))
                .thenReturn(List.of(stock, javascript, intern, backend, trainer, versioned, sales, developer));
        var query = new ApplyBatchService.Criteria(RESUME, "Java开发", "广州", "3-5K", "", "", 10,
                List.of(BOSS));

        var result = service.searchPlatform(USER, service.start(USER, query).id(), BOSS);

        assertEquals(4, result.excluded());
        assertEquals(List.of("后端开发实习生", "java实习生", "Java17 后端开发", "Java Developer"),
                result.candidates().stream().map(ApplyBatchService.Candidate::title).toList());
        assertEquals(List.of("SKILLS", "TITLE", "TITLE", "TITLE"),
                result.candidates().stream().map(ApplyBatchService.Candidate::keywordEvidence).toList());
        assertEquals(List.of(KEYWORD, KEYWORD, KEYWORD, KEYWORD),
                result.exclusions().stream().map(row -> row.reasons().get(0).field()).toList());
        assertEquals("命中技术关键词，职位标题未体现开发岗位", result.exclusions().get(2).reasons().get(0).message());
    }

    @Test
    void returnsAllFilterFailuresAndImportsKeywordMatchesBeforeThePersonalFiltersAndDisplayLimit() throws Exception {
        var first = job("Java 后端", "https://www.liepin.com/job/1234.shtml?from=search");
        var capped = job("Java 平台开发", "https://www.liepin.com/job/2345.shtml");
        var excluded = job("Java 后端实习", "https://www.liepin.com/job/3456.shtml");
        excluded.setCity("深圳");
        excluded.setSalary("3-5K");
        excluded.setEducation("高中");
        excluded.setDescription("协助维护后端接口并实现业务服务。");
        excluded.setIndustry("软件服务");
        excluded.setScale("100-499人");
        excluded.setStage("已上市");
        excluded.setWelfare(List.of("带薪年假"));
        excluded.setFilterMismatch(List.of("城市不匹配: 深圳 != 长沙", "学历不足: 高中 < 大专"));
        var unrelated = job("C++实习生", "https://www.liepin.com/job/4567.shtml");
        unrelated.setSkills(List.of("C++", "Qt"));
        var linkless = job("Java 开发工程师", "https://liepin.example.test/job/5678.shtml");
        when(collector.search(any(CollectorApplyClient.SearchQuery.class)))
                .thenReturn(List.of(first, first, capped, excluded, unrelated, linkless));
        var criteria = new ApplyBatchService.Criteria(RESUME, "Java开发", "长沙", "10-20K", "", "大专", 1,
                List.of(LIEPIN));

        var run = service.start(USER, criteria);
        var result = service.searchPlatform(USER, run.id(), LIEPIN);

        assertEquals(6, result.retrieved());
        assertEquals(2, result.excluded());
        assertEquals(2, result.overLimit());
        assertEquals(1, result.duplicateCandidates());
        assertEquals(List.of(CITY, SALARY, EDUCATION),
                result.exclusions().get(0).reasons().stream().map(ApplyBatchService.ExclusionReason::field).toList());
        assertEquals("高中", result.exclusions().get(0).education());
        assertEquals("https://www.liepin.com/job/3456.shtml", result.exclusions().get(0).jobUrl());
        assertEquals(3, result.ingest().receipt().inserted());
        assertEquals(1, result.ingest().missingLink());
        assertEquals(result, service.searchPlatform(USER, run.id(), LIEPIN));

        var body = ArgumentCaptor.forClass(byte[].class);
        var signature = ArgumentCaptor.forClass(String.class);
        verify(importer).ingest(signature.capture(), body.capture());
        assertTrue(JwtUtils.verifySearchJobIngest(signature.getValue(), body.getValue()));
        var batch = json.readValue(body.getValue(), SearchJobIngestBatch.class);
        assertEquals("liepin", batch.platform());
        assertEquals(List.of(first.getTitle(), capped.getTitle(), excluded.getTitle()),
                batch.jobs().stream().map(SearchJobIngestBatch.Posting::title).toList());
        assertEquals("https://www.liepin.com/job/1234.shtml", batch.jobs().get(0).sourceUrl());
        assertEquals(excluded.getDescription(), batch.jobs().get(2).description());
        assertEquals("软件服务", batch.jobs().get(2).industry());
        assertEquals(List.of("带薪年假"), batch.jobs().get(2).welfare());
        assertFalse(json.readTree(body.getValue()).has("resumeId"));
    }

    @Test
    void respectsExplicitInternshipRoleInKeyword() {
        when(collector.search(any(CollectorApplyClient.SearchQuery.class))).thenReturn(List.of(
                job("Java 后端开发工程师（无需实习经验）", "https://www.zhipin.com/job_detail/dev12345.html"),
                job("Java 实习生", "https://www.zhipin.com/job_detail/intern01.html"),
                job("Java Developer Intern", "https://www.zhipin.com/job_detail/intern02.html")));
        var query = new ApplyBatchService.Criteria(RESUME, "Java实习", "", "", "", "", 10, List.of(BOSS));

        var result = service.searchPlatform(USER, service.start(USER, query).id(), BOSS);

        assertEquals(2, result.candidates().size());
        assertEquals(1, result.excluded());
        assertEquals("命中技术关键词，职位标题未体现实习岗位", result.exclusions().get(0).reasons().get(0).message());
    }

    @Test
    void keepsCandidatesAndRetriesIngestWithoutRequeryingPlatform() {
        when(collector.search(any(CollectorApplyClient.SearchQuery.class))).thenReturn(
                List.of(job("Java 开发", "https://www.zhipin.com/job_detail/job12345.html")));
        when(importer.ingest(anyString(), any(byte[].class))).thenReturn(Result.error(503, "服务不可用"),
                Result.success(new SearchJobIngestBatch.Receipt(0, 1, 0, 0, 0)));
        var run = service.start(USER, criteria());

        var result = service.searchPlatform(USER, run.id(), BOSS);

        assertEquals(1, result.candidates().size());
        assertNull(result.error());
        assertEquals(1, result.ingest().submitted());
        assertNull(result.ingest().receipt());
        assertNotNull(result.ingest().error());
        assertEquals(result, service.searchPlatform(USER, run.id(), BOSS));
        assertThrows(IllegalArgumentException.class, () -> service.retryIngest(USER + 1, run.id(), BOSS));
        var retried = service.retryIngest(USER, run.id(), BOSS);
        assertEquals(1, retried.ingest().receipt().duplicated());
        assertEquals(result.candidates(), retried.candidates());
        assertEquals(retried, service.searchPlatform(USER, run.id(), BOSS));
        assertEquals(retried, service.retryIngest(USER, run.id(), BOSS));
        verify(collector, times(1)).search(any(CollectorApplyClient.SearchQuery.class));
        var body = ArgumentCaptor.forClass(byte[].class);
        verify(importer, times(2)).ingest(anyString(), body.capture());
        assertArrayEquals(body.getAllValues().get(0), body.getAllValues().get(1));
    }

    @Test
    void retriesOnlyTheLatestPayloadIfThePlatformPreviewWasLost() throws Exception {
        var older = job("旧 Java 岗位", "https://www.zhipin.com/job_detail/old12345.html");
        var current = job("当前 Java 岗位", "https://www.zhipin.com/job_detail/new12345.html");
        when(collector.search(any(CollectorApplyClient.SearchQuery.class)))
                .thenReturn(List.of(older), List.of(current));
        when(importer.ingest(anyString(), any(byte[].class))).thenReturn(Result.error(503, "暂不可用"),
                Result.error(503, "暂不可用"), Result.success(new SearchJobIngestBatch.Receipt(1, 0, 0, 0, 0)));
        UUID id = service.start(USER, criteria()).id();

        service.searchPlatform(USER, id, BOSS);
        records.remove("apply:batch:" + USER + ":" + id + ":BOSS");
        var result = service.searchPlatform(USER, id, BOSS);
        assertEquals("当前 Java 岗位", result.candidates().get(0).title());
        service.retryIngest(USER, id, BOSS);

        var body = ArgumentCaptor.forClass(byte[].class);
        verify(importer, times(3)).ingest(anyString(), body.capture());
        assertArrayEquals(body.getAllValues().get(1), body.getValue());
        var imported = json.readValue(body.getValue(), SearchJobIngestBatch.class);
        assertEquals(current.getSourceUrl(), imported.jobs().get(0).sourceUrl());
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
