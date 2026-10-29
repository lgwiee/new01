package com.smartrecruit.job.dto;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T157：采集端的「detail 失败原因」必须能被 Java 侧接住。
 *
 * <p>T157 之前 {@code pagination.detail} 与每条岗位的 {@code jd_error} 都在 DTO 里被丢掉，
 * 于是"15 条 detail 全失败"到了任务记录只剩一句 {@code UNKNOWN}——
 * 而采集端其实把原因（{@code aborted} 的人话、{@code jd_error} 的码）都返回了。
 * 这组用例钉的就是"别再丢一次"。
 *
 * <p><b>为什么用固定 JSON 夹具</b>：真打一次采集端就是一次真实请求额度 + 风控风险，
 * 而这里要验的是<b>反序列化契约</b>，与平台在线与否无关。
 *
 * <p><b>为什么 ObjectMapper 要关掉 FAIL_ON_UNKNOWN_PROPERTIES</b>：
 * 采集端 {@code pagination.detail} 还带了 {@code delay} 数组等本 DTO 不建模的键，
 * 生产用的 Spring Boot 默认 ObjectMapper 就是宽松的。测试必须复刻生产口径，
 * 否则会测出一个生产上不存在的失败。
 */
class BossSearchDetailDeserializeTest {

    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private static BossSearchResponse read(String fixture) throws Exception {
        try (InputStream in = BossSearchDetailDeserializeTest.class
                .getClassLoader().getResourceAsStream(fixture)) {
            assertNotNull(in, fixture + " 必须在 src/test/resources 下");
            return MAPPER.readValue(in, BossSearchResponse.class);
        }
    }

    @Test
    @DisplayName("带 pagination.detail：enabled/attempted/ok/failed/aborted 全部有值")
    void detailPresentIsParsed() throws Exception {
        BossSearchResponse resp = read("t157-search-with-detail.json");

        BossSearchResponse.Pagination p = resp.getPagination();
        assertNotNull(p, "pagination 必须解析出来");

        BossSearchResponse.Detail detail = p.getDetail();
        assertNotNull(detail, "T157 之前这里恒为 null —— 采集端给了 detail，DTO 却丢了");
        assertEquals(Boolean.TRUE, detail.getEnabled());
        assertEquals(15, detail.getAttempted());
        assertEquals(13, detail.getOk());
        assertEquals(2, detail.getFailed());
        // aborted 是"为什么这批 JD 是空的"的唯一答案，必须原样搬过来（Java 侧不改写风控码）
        assertEquals("第 3 条详情返回 37（限流/风控/掉登录），已立即停止", detail.getAborted());

        // 夹具里 detail 还带了 delay 数组（本 DTO 不建模）：不许因此炸掉
        assertEquals(1, p.getPage());
        assertEquals(Boolean.FALSE, p.getHasMore());
    }

    @Test
    @DisplayName("向后兼容：老采集端不带 pagination.detail → detail 为 null，不抛异常")
    void detailMissingStaysNull() {
        BossSearchResponse resp = assertDoesNotThrow(() -> read("t157-search-without-detail.json"),
                "字段缺失必须安静地变成 null，不能把整个检索结果判为失败");

        BossSearchResponse.Pagination p = resp.getPagination();
        assertNotNull(p);
        assertNull(p.getDetail(), "没有该键时必须为 null —— 行为与 T157 之前逐字一致");
        // 其余字段照旧解析，证明"多一个可选块"没有污染原有映射
        assertEquals(1, p.getPage());
        assertEquals(1, p.getPages());
        assertEquals(1, p.getCount());
        assertEquals(Boolean.FALSE, p.getHasMore());
        assertEquals(1, resp.getData().size());
    }

    @Test
    @DisplayName("detail 内部字段部分缺失：aborted 缺失 → null，计数照常")
    void detailPartialFieldsStayNull() throws Exception {
        String json = """
                {"ok": true, "pagination": {"page": 1, "detail": {"attempted": 15, "failed": 15}}}
                """;
        BossSearchResponse resp = MAPPER.readValue(json, BossSearchResponse.class);
        BossSearchResponse.Detail detail = resp.getPagination().getDetail();

        assertNotNull(detail, "detail 对象在，就不该整体丢成 null");
        assertEquals(15, detail.getAttempted());
        assertEquals(15, detail.getFailed());
        // 采集端还没触发安全阀时不会有 aborted；此时必须为 null，让上层落回"首个岗位错误"
        assertNull(detail.getAborted(), "没触发安全阀时 aborted 必须是 null，不能被填空成空串");
        assertNull(detail.getEnabled());
        assertNull(detail.getOk());
    }

    @Test
    @DisplayName("jd_error 存在：单条岗位的失败原因能读到")
    void jdErrorPresent() throws Exception {
        BossSearchResponse resp = read("t157-search-with-detail.json");

        BossJobItem failed = resp.getData().get(0);
        assertEquals("HTTP_409", failed.getJdError(),
                "每条的 jd_error 是 error_message 的第三级来源，不许再丢");

        // 顺带钉住"同一条岗位的正文"没被这个新字段挤掉
        assertEquals("t157-job-001", failed.getJobId());
        assertEquals("Java 开发工程师", failed.getTitle());
    }

    @Test
    @DisplayName("向后兼容：jd_error 缺失（成功岗位/老采集端）→ null，不抛异常")
    void jdErrorMissing() throws Exception {
        BossSearchResponse resp = read("t157-search-with-detail.json");

        BossJobItem ok = resp.getData().get(1);
        assertNull(ok.getJdError(), "成功取到正文的岗位没有 jd_error，必须是 null");
        assertNotNull(ok.getDescription(), "这条是 JD 成功样本，正文要照常解析");
        assertFalse(ok.getDescription().isBlank());
    }
}
