package com.smartrecruit.job.idempotency;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.result.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T215 单测：幂等命中 / 未命中 / 不带 requestId 三条路径。
 *
 * <p>只 mock Redis 的操作入口，用真实 ObjectMapper 做 JSON 往返 ——
 * "第二次返回同一份 body"是这一单的核心承诺，用真序列化才能证明。
 * 不连 Spring 上下文、不连数据库、不碰正在跑的 8080/8081 服务。
 */
class IdempotencyServiceTest {

    private static final TypeReference<Result<FakeData>> TYPE = new TypeReference<>() { };

    private StringRedisTemplate redis;
    private ValueOperations<String, String> ops;
    private IdempotencyService service;

    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        service = new IdempotencyService(redis, new ObjectMapper());
    }

    @Test
    @DisplayName("命中：回放首次 Result JSON，业务动作一次都不执行")
    void hitReturnsCachedBodyAndSkipsAction() throws Exception {
        FakeData first = new FakeData(99L, "第一次的结果");
        String cachedJson = new ObjectMapper().writeValueAsString(Result.success(first));
        when(ops.get(anyString())).thenReturn(cachedJson);

        AtomicInteger calls = new AtomicInteger();
        Result<FakeData> got = service.execute("offline-report", 42L, "rid-hit", TYPE, () -> {
            calls.incrementAndGet();
            return Result.success(new FakeData(1L, "不该执行"));
        });

        assertThat(got.getCode()).isEqualTo(200);
        assertThat(got.getData().getId()).isEqualTo(99L);
        assertThat(got.getData().getName()).isEqualTo("第一次的结果");
        assertThat(calls.get()).isZero();
        verify(ops, never()).setIfAbsent(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("未命中：SETNX 占坑 + 执行一次业务 + 写回执，key/TTL 符合契约")
    void missExecutesOnceAndCachesResult() {
        when(ops.get(anyString())).thenReturn(null);
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        AtomicInteger calls = new AtomicInteger();
        Result<FakeData> got = service.execute("offline-report", 42L, "rid-miss", TYPE,
                () -> Result.success(new FakeData((long) calls.incrementAndGet(), "首次")));

        assertThat(calls.get()).isEqualTo(1);
        assertThat(got.getData().getName()).isEqualTo("首次");

        ArgumentCaptor<String> claim = ArgumentCaptor.forClass(String.class);
        verify(ops).setIfAbsent(claim.capture(), eq("1"), eq(Duration.ofMinutes(10)));
        assertThat(claim.getValue()).isEqualTo("idem:job:offline-report:42:rid-miss");

        ArgumentCaptor<String> resultKey = ArgumentCaptor.forClass(String.class);
        verify(ops).set(resultKey.capture(), anyString(), eq(Duration.ofMinutes(10)));
        assertThat(resultKey.getValue()).isEqualTo("idem:result:job:offline-report:42:rid-miss");
    }

    @Test
    @DisplayName("不带 requestId：直接走业务，零 Redis 交互（向后兼容）")
    void noRequestIdBypassesRedis() {
        AtomicInteger calls = new AtomicInteger();
        Result<FakeData> got = service.execute("offline-report", 42L, null, TYPE,
                () -> Result.success(new FakeData((long) calls.incrementAndGet(), "原路径")));

        assertThat(calls.get()).isEqualTo(1);
        assertThat(got.getData().getName()).isEqualTo("原路径");
        verifyNoInteractions(redis);

        // 空串/纯空白与 null 同口径
        service.execute("offline-report", 42L, "   ", TYPE, () -> Result.success(new FakeData(2L, "x")));
        verifyNoInteractions(redis);
    }

    @Test
    @DisplayName("业务失败：释放占坑且不写回执，改正后可用同一 requestId 重试")
    void businessFailureReleasesClaim() {
        when(ops.get(anyString())).thenReturn(null);
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        Result<FakeData> got = service.execute("offline-report", 42L, "rid-fail", TYPE,
                () -> Result.error(400, "参数不对"));

        assertThat(got.getCode()).isEqualTo(400);
        verify(redis).delete("idem:job:offline-report:42:rid-fail");
        verify(ops, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("并发：SETNX 失败后等到首次回执，回放同一份 body")
    void concurrentCallWaitsForFirstResult() throws Exception {
        FakeData first = new FakeData(7L, "并发首次");
        String cachedJson = new ObjectMapper().writeValueAsString(Result.success(first));
        // 第 1 次读（回执优先）未命中，等待循环第 1 次读到
        when(ops.get(anyString())).thenReturn(null, cachedJson);
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);

        AtomicInteger calls = new AtomicInteger();
        Result<FakeData> got = service.execute("offline-report", 42L, "rid-race", TYPE,
                () -> Result.success(new FakeData((long) calls.incrementAndGet(), "不该执行")));

        assertThat(got.getData().getId()).isEqualTo(7L);
        assertThat(calls.get()).isZero();
    }

    @Test
    @DisplayName("T223：key 前缀带服务名 —— 同 requestId 在别的服务不会命中这里的回执")
    void keyCarriesServiceName() {
        assertThat(service.keyPrefix()).isEqualTo("idem:job:");

        when(ops.get(anyString())).thenReturn(null);
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        service.execute("offline-report", 42L, "rid-svc", TYPE,
                () -> Result.success(new FakeData(1L, "x")));

        verify(ops).setIfAbsent(eq("idem:job:offline-report:42:rid-svc"),
                anyString(), any(Duration.class));
        verify(ops).set(eq("idem:result:job:offline-report:42:rid-svc"),
                anyString(), any(Duration.class));
    }

    /** 真正的 DTO 有 Jackson 需要的 getter/setter，这里给个最小可序列化替身。 */
    public static class FakeData {
        private Long id;
        private String name;

        public FakeData() { }

        public FakeData(Long id, String name) {
            this.id = id;
            this.name = name;
        }

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
    }
}
