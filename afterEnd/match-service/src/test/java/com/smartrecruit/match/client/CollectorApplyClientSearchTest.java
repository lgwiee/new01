package com.smartrecruit.match.client;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class CollectorApplyClientSearchTest {

    @Test
    void sendsTheChosenPlatformAndFiltersIncludingLiteralPlusSigns() throws Exception {
        HttpServer collector = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<Map<String, String>> seen = new AtomicReference<>();
        collector.createContext("/api/jobs/search", exchange -> {
            seen.set(Arrays.stream(exchange.getRequestURI().getRawQuery().split("&"))
                    .map(item -> item.split("=", 2))
                    .collect(Collectors.toMap(pair -> pair[0],
                            pair -> URLDecoder.decode(pair[1], StandardCharsets.UTF_8))));
            byte[] body = """
                    {"ok":true,"jobs":[{"job_name":"后端工程师","company_name":"样例公司",
                    "job_url":"https://www.liepin.com/job/1234.shtml","skills":["C++"],
                    "filter_mismatch":["城市不匹配"]}]}
                    """.getBytes(StandardCharsets.UTF_8);
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        collector.start();
        try {
            CollectorApplyClient client = new CollectorApplyClient("http://127.0.0.1:" + collector.getAddress().getPort());
            var result = client.search(new CollectorApplyClient.SearchQuery("liepin", "C++ 后端", "长沙",
                    "10-20K", "应届", "本科", 45));
            assertEquals("后端工程师", result.get(0).getTitle());
            assertEquals(List.of("城市不匹配"), result.get(0).getFilterMismatch());
            assertEquals(Map.of("query", "C++ 后端", "page", "1", "pages", "2", "count", "80", "platform", "liepin",
                    "city", "长沙", "salary", "10-20K", "experience", "应届", "education", "本科"), seen.get());
        } finally {
            collector.stop(0);
        }
    }
}
