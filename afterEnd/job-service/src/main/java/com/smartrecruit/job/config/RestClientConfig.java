package com.smartrecruit.job.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 调用 Python 采集端用的 HTTP 客户端。
 *
 * <p>采集端走浏览器通道，单次搜索实测 17~20 秒，翻页时更久，
 * 所以读超时必须放宽，否则 Java 侧会提前断开。
 *
 * <p>这里刻意 <b>不</b> 设置 baseUrl / UriBuilderFactory：URL 的拼接与编码全部由
 * {@code BossApiClient} 用完整 URI 完成，避免框架再加工导致中文双重编码。
 * 详见 BossApiClient 类注释。
 */
@Configuration
public class RestClientConfig {

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 180_000;

    @Bean
    public RestClient bossRestClient() {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        requestFactory.setReadTimeout(READ_TIMEOUT_MS);

        return RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }
}
