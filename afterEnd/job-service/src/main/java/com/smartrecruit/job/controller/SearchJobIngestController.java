package com.smartrecruit.job.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.job.SearchJobIngestBatch;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.job.dto.BossJobItem;
import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.dto.IngestResponse;
import com.smartrecruit.job.platform.Platforms;
import com.smartrecruit.job.service.JobIngestService;
import com.smartrecruit.job.util.SourceJobIdExtractor;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Imports the records already collected by match-service using the usual job ingest pipeline. */
@RestController
@RequiredArgsConstructor
public class SearchJobIngestController {

    private static final Map<String, Set<String>> SOURCE_HOSTS = Map.of(
            Platforms.BOSS, Set.of("www.zhipin.com"),
            Platforms.ZHILIAN, Set.of("jobs.zhaopin.com", "www.zhaopin.com"),
            Platforms.LIEPIN, Set.of("liepin.com", "www.liepin.com"));
    private static final Map<String, Pattern> ADDITIONAL_POSTING_IDS = Map.of(
            "www.zhipin.com", Pattern.compile("/job_detail/([A-Za-z0-9_~-]{1,160})\\.html"),
            "jobs.zhaopin.com", Pattern.compile("/(CC[A-Za-z0-9]*J[A-Za-z0-9]{1,40})\\.html", Pattern.CASE_INSENSITIVE),
            "www.zhaopin.com", Pattern.compile("/jobdetail/([A-Za-z0-9_-]{1,160})\\.html?"));

    private final ObjectMapper json;
    private final JobIngestService jobs;

    @PostMapping(value = SearchJobIngestBatch.PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
    public Result<SearchJobIngestBatch.Receipt> ingest(
            @RequestHeader(name = SearchJobIngestBatch.SIGNATURE_HEADER, required = false) String signature,
            @RequestBody byte[] body) throws IOException {
        if (body.length > SearchJobIngestBatch.MAX_BYTES) {
            return Result.error(413, "岗位入库请求体过大");
        }
        if (!JwtUtils.verifySearchJobIngest(signature, body)) {
            return Result.error(403, "内部岗位入库签名无效");
        }
        SearchJobIngestBatch batch = json.readValue(body, SearchJobIngestBatch.class);
        if (batch == null || batch.platform() == null || batch.platform().isBlank()
                || batch.jobs() == null || batch.jobs().isEmpty() || batch.jobs().size() > SearchJobIngestBatch.MAX_JOBS
                || batch.jobs().stream().anyMatch(Objects::isNull)) {
            return Result.error(400, "岗位来源或批次条数无效");
        }
        String source = Platforms.normalize(batch.platform());
        if (!SOURCE_HOSTS.containsKey(source)) {
            return Result.error(400, "岗位来源无效");
        }
        IngestRequest request = new IngestRequest();
        request.setSource(source);
        request.setPlatform(batch.platform());
        request.setRawText(json.writeValueAsString(batch.jobs().stream().map(posting -> importItem(source, posting)).toList()));
        IngestResponse result = jobs.ingest(request);
        return Result.success(new SearchJobIngestBatch.Receipt(result.getInserted(), result.getDuplicated(),
                result.getBackfilled(), result.getFailed(), result.getGuardRejected()));
    }

    private BossJobItem importItem(String source, SearchJobIngestBatch.Posting posting) {
        BossJobItem item = json.convertValue(posting, BossJobItem.class);
        String id = postingId(source, posting.sourceUrl());
        item.setJobId(id);
        if (id == null) {
            item.setSourceUrl(null);
        }
        return item;
    }

    private static String postingId(String source, String link) {
        if (link == null) {
            return null;
        }
        try {
            URI url = URI.create(link);
            String host = url.getHost();
            if (host == null || !SOURCE_HOSTS.get(source).contains(host) || !"https".equals(url.getScheme())
                    || url.getRawUserInfo() != null || url.getPort() != -1) {
                return null;
            }
            String id = SourceJobIdExtractor.extract(link);
            if (id != null) {
                return id;
            }
            // Support verified URL shapes outside the existing ID deduper, which will still use URL hashing.
            Pattern pattern = ADDITIONAL_POSTING_IDS.get(host);
            if (pattern != null) {
                var posting = pattern.matcher(url.getRawPath());
                return posting.matches() ? posting.group(1) : null;
            }
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        return null;
    }
}
