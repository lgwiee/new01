package com.smartrecruit.match.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.job.SearchJobIngestBatch;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.match.client.CollectorApplyClient;
import com.smartrecruit.match.client.CollectorJobItem;
import com.smartrecruit.match.feign.SearchJobIngestClient;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.mapper.ApplyQueueMapper;
import com.smartrecruit.match.mapper.ScoringDataMapper;
import com.smartrecruit.match.scoring.ApplyQueueScorer;
import com.smartrecruit.match.scoring.MatchScoringEngine;
import com.smartrecruit.match.scoring.model.ResumeSkillRow;
import com.smartrecruit.match.support.BossPostings;
import com.smartrecruit.match.support.GreetingFingerprint;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** One search round plus the immutable selection confirmed by its owner. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApplyBatchService {

    private static final Duration SEARCH_TTL = Duration.ofHours(2);
    private static final Duration CONFIRMED_TTL = Duration.ofDays(30);
    private static final Duration PLATFORM_LEASE = Duration.ofMinutes(2);
    private static final DefaultRedisScript<Long> RELEASE_LEASE = new DefaultRedisScript<>("""
            if redis.call('get', KEYS[1]) == ARGV[1] then
                return redis.call('del', KEYS[1])
            end
            return 0
            """, Long.class);
    private static final int MAX_PER_PLATFORM = 50;
    private static final int MAX_COLLECTED_DESCRIPTION = 8000;
    private static final String SEARCH = "search";
    private static final String CONFIRMED = "confirmed";

    private final ApplyQueueMapper resumes;
    private final ScoringDataMapper skills;
    private final CollectorApplyClient collector;
    private final SearchJobIngestClient jobIngest;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    public enum Platform {
        BOSS("zhipin"), ZHILIAN("zhilian"), LIEPIN("liepin");

        private final String collectorKey;

        Platform(String collectorKey) {
            this.collectorKey = collectorKey;
        }

        String posting(String link) {
            if (this == BOSS) {
                return BossPostings.normalize(link);
            }
            if (link == null || link.isBlank()) {
                return null;
            }
            try {
                URI url = URI.create(link.strip());
                String host = url.getHost();
                String path = url.getRawPath();
                if (host == null || path == null || url.getRawUserInfo() != null || url.getPort() != -1
                        || !Set.of("https", "http").contains(String.valueOf(url.getScheme()).toLowerCase(Locale.ROOT))) {
                    return null;
                }
                host = host.toLowerCase(Locale.ROOT);
                boolean jobPage = switch (this) {
                    case LIEPIN -> Set.of("www.liepin.com", "liepin.com").contains(host)
                            && path.matches("/(?:job|a)/[0-9]{4,20}[.]shtml");
                    case ZHILIAN -> host.equals("jobs.zhaopin.com")
                            && path.matches("(?i)/CC[A-Za-z0-9]*J[A-Za-z0-9]{1,40}[.]html?")
                            || host.equals("www.zhaopin.com") && path.matches("/jobdetail/[A-Za-z0-9_-]+[.]html?");
                    default -> false;
                };
                return jobPage ? "https://" + host + path : null;
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    public record Criteria(Long resumeId, String keyword, String city, String salary, String experience,
                           String education, Integer limit, List<Platform> platforms) {
    }

    public record ResumeSnapshot(Long id, String name, Integer version, LocalDateTime updatedAt) {
    }

    public record Search(UUID id, ResumeSnapshot resume, Criteria criteria) {
    }

    private record ResumeInputs(ResumeSnapshot resume, String expectedCity, String expectedSalary,
                                List<String> skills, String revision) {
    }

    private record StoredSearch(Search search, ResumeInputs inputs) {
    }

    public record Candidate(String id, Platform platform, String title, String company, String city,
                            String salary, String jobUrl, boolean scored, Integer score,
                            List<String> hitSkills, List<String> missSkills, String keywordEvidence) {
    }

    public enum FilterField { KEYWORD, CITY, SALARY, EXPERIENCE, EDUCATION, OTHER }

    public record ExclusionReason(FilterField field, String message) {
    }

    public record ExcludedJob(String title, String company, String city, String salary, String experience,
                              String education, String jobUrl, List<ExclusionReason> reasons) {
    }

    public record IngestStatus(int submitted, int missingLink, SearchJobIngestBatch.Receipt receipt, String error) {
    }

    public record Preview(Platform platform, List<Candidate> candidates, int excluded, String error, boolean retryable,
                          Integer retrieved, Integer overLimit, Integer duplicateCandidates,
                          List<ExcludedJob> exclusions, IngestStatus ingest) {
        Preview withIngest(IngestStatus updated) {
            return new Preview(platform, candidates, excluded, error, retryable, retrieved,
                    overLimit, duplicateCandidates, exclusions, updated);
        }
    }

    public record Selection(Platform platform, String id) {
    }

    public enum JobStatus { PLATFORM_REQUIRED, LINK_UNAVAILABLE }

    public record PlanJob(String id, Platform platform, String title, String company, String jobUrl,
                          JobStatus status, String reason) {
    }

    public record Confirmed(UUID id, ResumeSnapshot resume, Instant confirmedAt, List<PlanJob> jobs) {
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Search start(Long userId, Criteria input) {
        if (input == null || input.resumeId() == null || input.resumeId() <= 0) {
            throw new IllegalArgumentException("请选择用于本轮的已解析简历");
        }
        String keyword = clean(input.keyword(), 100, "职位关键词");
        if (keyword.isEmpty()) {
            throw new IllegalArgumentException("请填写职位关键词");
        }
        if (input.platforms() == null || input.platforms().isEmpty() || input.platforms().stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("请选择至少一个招聘平台");
        }
        int limit = input.limit() == null ? 10 : input.limit();
        if (limit < 1 || limit > MAX_PER_PLATFORM) {
            throw new IllegalArgumentException("每个平台的候选上限须为 1 到 50");
        }
        List<Platform> platforms = List.copyOf(new LinkedHashSet<>(input.platforms()));
        Criteria criteria = new Criteria(input.resumeId(), keyword, clean(input.city(), 40, "城市"),
                clean(input.salary(), 40, "薪资"), clean(input.experience(), 40, "经验"),
                clean(input.education(), 40, "学历"), limit, platforms);
        ResumeInputs inputs = resumeInputs(userId, input.resumeId());
        Search run = new Search(UUID.randomUUID(), inputs.resume(), criteria);
        if (!store(userId, run.id(), SEARCH, new StoredSearch(run, inputs), SEARCH_TTL)) {
            throw new IllegalStateException("本轮检索未能保存，请重新开始");
        }
        return run;
    }

    public Preview searchPlatform(Long userId, UUID id, Platform platform) {
        StoredSearch run = requireAllowedPlatform(userId, id, platform);
        String part = platform.name();
        Preview previous = read(userId, id, part, Preview.class);
        if (previous != null) {
            return previous;
        }
        return withPlatformLease(userId, id, platform, () -> {
            Preview cached = read(userId, id, part, Preview.class);
            if (cached != null) {
                return cached;
            }
            Preview result = lookup(userId, platform, run);
            if (result.retryable()) {
                return result;
            }
            return store(userId, id, part, result, SEARCH_TTL) ? result : requirePreview(userId, id, platform);
        });
    }

    public Preview retryIngest(Long userId, UUID id, Platform platform) {
        requireAllowedPlatform(userId, id, platform);
        return withPlatformLease(userId, id, platform, () -> {
            Preview cached = requirePreview(userId, id, platform);
            if (cached.ingest() == null || cached.ingest().error() == null) {
                return cached;
            }
            String part = "ingest:" + platform.name();
            SearchJobIngestBatch batch = read(userId, id, part, SearchJobIngestBatch.class);
            if (batch == null) {
                throw new IllegalArgumentException("本轮入库数据已过期，请重新检索");
            }
            IngestStatus status = ingest(platform, batch, cached.ingest().missingLink());
            Preview result = cached.withIngest(status);
            if (status.error() == null) {
                redis.opsForValue().set(key(userId, id, platform.name()), pack(result), SEARCH_TTL);
                redis.delete(key(userId, id, part));
            }
            return result;
        });
    }

    private StoredSearch requireAllowedPlatform(Long userId, UUID id, Platform platform) {
        StoredSearch run = requireSearch(userId, id);
        if (platform == null || !run.search().criteria().platforms().contains(platform)) {
            throw new IllegalArgumentException("该平台不在本轮检索范围内");
        }
        return run;
    }

    private Preview withPlatformLease(Long userId, UUID id, Platform platform, Supplier<Preview> action) {
        String lock = key(userId, id, "running:" + platform.name());
        String lease = UUID.randomUUID().toString();
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(lock, lease, PLATFORM_LEASE))) {
            Preview previous = read(userId, id, platform.name(), Preview.class);
            if (previous != null) {
                return previous;
            }
            throw new IllegalStateException("该平台检索正在处理，请稍后查看");
        }
        try {
            return action.get();
        } finally {
            try {
                redis.execute(RELEASE_LEASE, List.of(lock), lease);
            } catch (DataAccessException e) {
                log.warn("平台检索占用待过期：batchId={}, platform={}", id, platform);
            }
        }
    }

    private Preview lookup(Long userId, Platform platform, StoredSearch run) {
        Criteria c = run.search().criteria();
        var jobQuery = new CollectorApplyClient.SearchQuery(platform.collectorKey, c.keyword(), c.city(),
                c.salary(), c.experience(), c.education(), c.limit());
        List<CollectorJobItem> found;
        try {
            found = collector.search(jobQuery);
        } catch (CollectorApplyClient.SearchFailure e) {
            return new Preview(platform, List.of(), 0, e.getMessage(), e.retryable(), null, null, null, null, null);
        }

        ResumeInputs resume = run.inputs();
        var keyword = new ApplyKeywordMatcher(c.keyword());
        BigDecimal[] payFilter = MatchScoringEngine.parseSalaryRange(c.salary());
        BigDecimal[] expectedPay = MatchScoringEngine.parseSalaryRange(
                c.salary().isEmpty() ? resume.expectedSalary() : c.salary());
        List<ExcludedJob> exclusions = new ArrayList<>();
        Map<String, Candidate> candidates = new LinkedHashMap<>();
        Map<String, SearchJobIngestBatch.Posting> importable = new LinkedHashMap<>();
        Set<String> missingLinks = new LinkedHashSet<>();
        for (CollectorJobItem job : found) {
            BigDecimal[] actualPay = MatchScoringEngine.parseSalaryRange(job.getSalary());
            String url = platform.posting(job.getSourceUrl());
            String dedupeKey = url != null ? url : job.getPlatformJobId();
            if (dedupeKey == null || dedupeKey.isBlank()) {
                dedupeKey = job.getTitle() + "|" + job.getCompany() + "|" + job.getCity();
            }
            var evidence = keyword.match(job.getTitle(), job.getSkills());
            String keywordFailure = null;
            if (evidence == null) {
                keywordFailure = "职位标题和技能未匹配「" + c.keyword() + "」";
            } else if (keyword.missesDevelopmentRole(job.getTitle())) {
                keywordFailure = "命中技术关键词，职位标题未体现开发岗位";
            } else if (keyword.missesInternshipRole(job.getTitle())) {
                keywordFailure = "命中技术关键词，职位标题未体现实习岗位";
            }
            if (keywordFailure == null) {
                if (url == null) {
                    missingLinks.add(dedupeKey);
                } else {
                    importable.putIfAbsent(url, new SearchJobIngestBatch.Posting(url, job.getSecurityId(),
                            job.getTitle(), job.getCompany(), job.getCity(), job.getDistrict(),
                            job.getSalary(), job.getExperience(), job.getEducation(), job.getSkills(),
                            abbreviateDescription(job.getDescription()), job.getIndustry(), job.getScale(),
                            job.getStage(), job.getWelfare()));
                }
            }
            List<ExclusionReason> reasons = exclusionReasons(c, job, keywordFailure, payFilter, actualPay);
            if (!reasons.isEmpty()) {
                exclusions.add(new ExcludedJob(job.getTitle(), job.getCompany(), job.getCity(), job.getSalary(),
                        job.getExperience(), job.getEducation(), url, reasons));
                continue;
            }
            if (candidates.containsKey(dedupeKey)) {
                continue;
            }
            var score = ApplyQueueScorer.score(c.keyword(), c.city().isEmpty() ? resume.expectedCity() : c.city(),
                    monthlyK(expectedPay), resume.skills(), job.getTitle(), job.getCity(), job.getDistrict(),
                    monthlyK(actualPay), job.getSkills());
            boolean scored = !score.hitSkills.isEmpty() || !score.missSkills.isEmpty();
            candidates.put(dedupeKey, new Candidate(UUID.randomUUID().toString(), platform, job.getTitle(),
                    job.getCompany(), job.getCity(), job.getSalary(), url, scored, scored ? score.total : null,
                    score.hitSkills, score.missSkills, evidence.name()));
        }
        List<Candidate> ranked = candidates.values().stream()
                .sorted(Comparator.comparing(Candidate::score, Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(c.limit())
                .toList();
        var batch = new SearchJobIngestBatch(platform.collectorKey, List.copyOf(importable.values()));
        IngestStatus ingest = ingest(platform, batch, missingLinks.size());
        if (ingest.error() != null) {
            redis.opsForValue().set(key(userId, run.search().id(), "ingest:" + platform.name()), pack(batch), SEARCH_TTL);
        }
        return new Preview(platform, ranked, exclusions.size(), null, false, found.size(),
                candidates.size() - ranked.size(), found.size() - exclusions.size() - candidates.size(),
                List.copyOf(exclusions), ingest);
    }

    private static List<ExclusionReason> exclusionReasons(Criteria criteria, CollectorJobItem job,
                                                          String keywordFailure,
                                                          BigDecimal[] desiredPay, BigDecimal[] actualPay) {
        Map<FilterField, ExclusionReason> reasons = new LinkedHashMap<>();
        if (keywordFailure != null) {
            reason(reasons, FilterField.KEYWORD, keywordFailure);
        }
        if (!criteria.city().isEmpty() && job.getCity() != null && !job.getCity().isBlank()
                && !job.getCity().contains(criteria.city())) {
            reason(reasons, FilterField.CITY, "岗位城市「" + job.getCity() + "」与所选「" + criteria.city() + "」不符");
        }
        if (!salaryMatches(criteria.salary(), desiredPay, actualPay)) {
            reason(reasons, FilterField.SALARY, "岗位薪资「" + job.getSalary() + "」与所选「" + criteria.salary() + "」不重叠");
        }
        if ("应届".equals(criteria.experience())) {
            BigDecimal minimum = MatchScoringEngine.parseExperienceMinYears(job.getExperience());
            if (minimum != null && minimum.signum() > 0) {
                reason(reasons, FilterField.EXPERIENCE, "岗位经验要求「" + job.getExperience() + "」，所选为「应届」");
            }
        }
        for (String message : job.getFilterMismatch()) {
            FilterField field = switch (message.substring(0, Math.min(2, message.length()))) {
                case "城市" -> FilterField.CITY;
                case "薪资" -> FilterField.SALARY;
                case "经验" -> FilterField.EXPERIENCE;
                case "学历" -> FilterField.EDUCATION;
                default -> FilterField.OTHER;
            };
            reason(reasons, field, message);
        }
        return List.copyOf(reasons.values());
    }

    private static void reason(Map<FilterField, ExclusionReason> reasons, FilterField field, String message) {
        reasons.putIfAbsent(field, new ExclusionReason(field, message));
    }

    private IngestStatus ingest(Platform platform, SearchJobIngestBatch batch, int missingLinks) {
        int submitted = batch.jobs().size();
        if (submitted == 0) {
            return new IngestStatus(0, missingLinks, new SearchJobIngestBatch.Receipt(0, 0, 0, 0, 0), null);
        }
        try {
            byte[] body = json.writeValueAsBytes(batch);
            if (body.length > SearchJobIngestBatch.MAX_BYTES) {
                throw new IllegalStateException("岗位入库请求体过大");
            }
            var response = jobIngest.ingest(JwtUtils.signSearchJobIngest(body), body);
            if (response != null && Integer.valueOf(200).equals(response.getCode()) && response.getData() != null) {
                return new IngestStatus(submitted, missingLinks, response.getData(), null);
            }
            log.warn("岗位检索入库未被接受：platform={}, code={}", platform,
                    response == null ? null : response.getCode());
        } catch (FeignException | IllegalStateException | JsonProcessingException e) {
            log.warn("未能确认岗位检索入库结果：platform={}, type={}", platform, e.getClass().getSimpleName());
        }
        return new IngestStatus(submitted, missingLinks, null, "暂未能确认入库结果");
    }

    private static String abbreviateDescription(String description) {
        return description != null && description.length() > MAX_COLLECTED_DESCRIPTION
                ? description.substring(0, MAX_COLLECTED_DESCRIPTION) : description;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Confirmed confirm(Long userId, UUID id, List<Selection> selections) {
        if (selections == null || selections.isEmpty() || selections.size() > MAX_PER_PLATFORM * Platform.values().length
                || selections.stream().anyMatch(pick -> pick == null || pick.platform() == null
                        || pick.id() == null || pick.id().isBlank())) {
            throw new IllegalArgumentException("请选择本轮需要提交的岗位");
        }
        Set<Selection> picks = new LinkedHashSet<>(selections);
        Confirmed previous = read(userId, id, CONFIRMED, Confirmed.class);
        if (previous != null) {
            return repeatConfirmation(previous, picks);
        }
        StoredSearch stored = requireSearch(userId, id);
        Search run = stored.search();
        if (!stored.inputs().equals(resumeInputs(userId, run.resume().id()))) {
            throw new IllegalArgumentException("所选简历在检索期间已更新，请重新检索");
        }
        Map<Platform, Map<String, Candidate>> byPlatform = new EnumMap<>(Platform.class);
        List<PlanJob> jobs = new ArrayList<>();
        for (Selection pick : picks) {
            Map<String, Candidate> available = byPlatform.computeIfAbsent(pick.platform(), platform ->
                    requirePreview(userId, id, platform).candidates().stream()
                            .collect(Collectors.toMap(Candidate::id, candidate -> candidate)));
            Candidate candidate = available.get(pick.id());
            if (candidate == null) {
                throw new IllegalArgumentException("所选岗位已不在本轮结果中，请重新选择");
            }
            boolean hasPosting = candidate.jobUrl() != null;
            jobs.add(new PlanJob(candidate.id(), candidate.platform(), candidate.title(), candidate.company(),
                    candidate.jobUrl(), hasPosting ? JobStatus.PLATFORM_REQUIRED : JobStatus.LINK_UNAVAILABLE,
                    hasPosting ? "请打开原岗位，在招聘平台提交所选简历。"
                            : "采集结果缺少可核验的岗位链接，请在该平台按岗位名称查找。"));
        }
        Confirmed result = new Confirmed(id, run.resume(), Instant.now(), List.copyOf(jobs));
        return store(userId, id, CONFIRMED, result, CONFIRMED_TTL)
                ? result : repeatConfirmation(getConfirmed(userId, id), picks);
    }

    public Confirmed getConfirmed(Long userId, UUID id) {
        Confirmed saved = read(userId, id, CONFIRMED, Confirmed.class);
        if (saved == null) {
            throw new IllegalArgumentException("投递清单不存在或已过期");
        }
        return saved;
    }

    private static Confirmed repeatConfirmation(Confirmed existing, Set<Selection> picks) {
        Set<Selection> confirmed = existing.jobs().stream()
                .map(job -> new Selection(job.platform(), job.id())).collect(Collectors.toSet());
        if (!confirmed.equals(picks)) {
            throw new IllegalArgumentException("本轮清单已确认。需要选择其他岗位时请开始新一轮检索");
        }
        return existing;
    }

    private static ResumeSnapshot snapshot(ResumeDTO resume) {
        String file = resume.getFileUrl() == null ? "" : resume.getFileUrl();
        String name = file.substring(Math.max(file.lastIndexOf('/'), file.lastIndexOf('\\')) + 1);
        return new ResumeSnapshot(resume.getId(), name.isBlank() ? "简历 #" + resume.getId() : name,
                resume.getVersion(), resume.getUpdatedAt());
    }

    private ResumeDTO ownedResume(Long userId, Long resumeId) {
        ResumeDTO resume = resumes.selectOwnedResume(userId, resumeId);
        if (resume == null) {
            throw new IllegalArgumentException("所选简历不存在或未解析，请重新选择");
        }
        return resume;
    }

    private ResumeInputs resumeInputs(Long userId, Long id) {
        ResumeDTO current = ownedResume(userId, id);
        List<String> names = skills.selectResumeSkills(id).stream()
                .filter(Objects::nonNull).map(ResumeSkillRow::getSkillName)
                .filter(Objects::nonNull).map(String::strip).filter(name -> !name.isEmpty()).distinct().sorted().toList();
        try {
            // 秒级更新时间相同也能识别简历资料或技能变化。
            String revision = GreetingFingerprint.sha256Hex(json.writeValueAsString(current));
            return new ResumeInputs(snapshot(current), current.getExpectedCity(), current.getExpectedSalary(), names,
                    revision);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取简历版本", e);
        }
    }

    private static boolean salaryMatches(String filter, BigDecimal[] desired, BigDecimal[] actual) {
        if (desired == null || actual == null) {
            return true;
        }
        return (filter.endsWith("以下") || actual[1].compareTo(desired[0]) >= 0)
                && (filter.endsWith("以上") || actual[0].compareTo(desired[1]) <= 0);
    }

    private static String monthlyK(BigDecimal[] range) {
        return range == null ? null : range[0].stripTrailingZeros().toPlainString() + "-"
                + range[1].stripTrailingZeros().toPlainString() + "K";
    }

    private StoredSearch requireSearch(Long userId, UUID id) {
        StoredSearch saved = read(userId, id, SEARCH, StoredSearch.class);
        if (saved == null) {
            throw new IllegalArgumentException("本轮检索不存在或已过期，请重新检索");
        }
        return saved;
    }

    private Preview requirePreview(Long userId, UUID id, Platform platform) {
        Preview saved = read(userId, id, platform.name(), Preview.class);
        if (saved == null) {
            throw new IllegalArgumentException("该平台结果已失效，请先检索该平台");
        }
        return saved;
    }

    private static String clean(String value, int max, String field) {
        String text = value == null ? "" : value.strip();
        if (text.length() > max) {
            throw new IllegalArgumentException(field + "过长");
        }
        return text;
    }

    private static String key(Long userId, UUID id, String part) {
        return "apply:batch:" + userId + ":" + id + ":" + part;
    }

    private <T> T read(Long userId, UUID id, String part, Class<T> type) {
        String value = redis.opsForValue().get(key(userId, id, part));
        if (value == null) {
            return null;
        }
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取本轮投递数据，请重新检索", e);
        }
    }

    private boolean store(Long userId, UUID id, String part, Object value, Duration ttl) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key(userId, id, part), pack(value), ttl));
    }

    private String pack(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("本轮投递数据未能保存", e);
        }
    }
}
