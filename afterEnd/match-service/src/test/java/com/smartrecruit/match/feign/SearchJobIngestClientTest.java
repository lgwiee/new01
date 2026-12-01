package com.smartrecruit.match.feign;

import com.smartrecruit.common.job.SearchJobIngestBatch;
import com.smartrecruit.match.config.FeignAuthPropagationInterceptor;
import feign.Feign;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.http.HttpMessageConverters;
import org.springframework.cloud.openfeign.support.SpringDecoder;
import org.springframework.cloud.openfeign.support.SpringEncoder;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SearchJobIngestClientTest {

    @Test
    void transportsTheExactSignedUtf8BodyAndReadsTheTypedReceipt() {
        byte[] body = "{\"title\":\"后端开发实习\"}".getBytes(StandardCharsets.UTF_8);
        var converters = new HttpMessageConverters();
        var client = Feign.builder()
                .contract(new SpringMvcContract())
                .encoder(new SpringEncoder(() -> converters))
                .decoder(new SpringDecoder(() -> converters))
                .requestInterceptor(new FeignAuthPropagationInterceptor())
                .client((request, options) -> {
                    assertEquals("http://job-service" + SearchJobIngestBatch.PATH, request.url());
                    assertEquals(List.of("fixture-signature"),
                            List.copyOf(request.headers().get(SearchJobIngestBatch.SIGNATURE_HEADER)));
                    assertArrayEquals(body, request.body());
                    assertFalse(request.headers().containsKey("Authorization"));
                    return Response.builder().status(200).request(request)
                            .headers(Map.of("Content-Type", List.of("application/json")))
                            .body("""
                                    {"code":200,"data":{"inserted":1,"duplicated":2,"backfilled":0,"failed":0}}
                                    """, StandardCharsets.UTF_8).build();
                })
                .target(SearchJobIngestClient.class, "http://job-service");

        var incoming = new MockHttpServletRequest();
        incoming.addHeader("Authorization", "Bearer browser-session-fixture");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(incoming));
        try {
            var result = client.ingest("fixture-signature", body);

            assertEquals(200, result.getCode());
            assertEquals(new SearchJobIngestBatch.Receipt(1, 2, 0, 0, 0), result.getData());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }
}
