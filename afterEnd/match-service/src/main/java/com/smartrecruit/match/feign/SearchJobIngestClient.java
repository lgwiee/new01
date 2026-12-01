package com.smartrecruit.match.feign;

import com.smartrecruit.common.job.SearchJobIngestBatch;
import com.smartrecruit.common.result.Result;
import feign.Request;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.concurrent.TimeUnit;

@FeignClient(name = "job-service", contextId = "searchJobIngestClient",
        configuration = SearchJobIngestClient.Transport.class)
public interface SearchJobIngestClient {

    @PostMapping(value = SearchJobIngestBatch.PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
    Result<SearchJobIngestBatch.Receipt> ingest(
            @RequestHeader(SearchJobIngestBatch.SIGNATURE_HEADER) String signature, @RequestBody byte[] body);

    class Transport {
        @Bean
        Request.Options searchJobIngestOptions() {
            return new Request.Options(2, TimeUnit.SECONDS, 12, TimeUnit.SECONDS, false);
        }
    }
}
