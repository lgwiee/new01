package com.smartrecruit.common.idempotency;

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
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T223 ②：幂等公共实现的行为契约（T215 的五条 + 跨服务不串）。
 *
 * <p>用 <b>真实 ObjectMapper</b> 做 JSON 往返、用一个 HashMap 当 Redis 的替身 ——
 * "第二次返回同一份 body"和"跨服务命中不同 key"这两条承诺，
 * 只有在真序列化 + 真 key 比较下才能证明。不启 Spring 上下文、不碰正在跑的服务。
 */
class IdempotencySupportTest {

    private static final TypeReference<Result<FakeData>> TYPE = new TypeReference<>() { };

    private StringRedisTemplate redis;
    private ValueOperations<String, String> ops;
    private Map<String, String> store;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        ops = mock(ValueOperations.class);
        store = new HashMap<>();
        when(redis.opsForValue()).thenReturn(ops);
        // 内存版 SETNX/GET/SET：断言的是 key 语义，不是 Mockito 的调用次数
        when(ops.get(anyString())).thenAnswer(inv -> store.get(inv.getArgument(0, String.class)));
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(inv -> store.putIfAbsent(inv.getArgument(0), inv.getArgument(1)) == null);
        doAnswer(inv -> {
            store.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(ops).set(anyString(), anyString(), any(Duration.class));
        when(redis.delete(anyString())).thenAnswer(inv -> store.remove(inv.getArgument(0, String.class)) != null);
    }

    private IdempotencySupport support(String service) {
        return new IdempotencySupport(redis, new ObjectMapper(), service);
    }

    @Test
    @DisplayName("命中：回放首次 Result JSON，业务动作一次都不执行")
    void hitReplaysCachedBody() throws Exception {
        String cached = new ObjectMapper().writeValueAsString(Result.success(new FakeData(99L, "第一次的结果")));
        store.put("idem:result:match:application:42:rid-hit", cached);

        AtomicInteger calls = new AtomicInteger();
        Result<FakeData> got = support("match").execute("application", 42L, "rid-hit", TYPE, () -> {
            calls.incrementAndGet();
            return Result.success(new FakeData(1L, "不该执行"));
        });

        assertThat(got.getData().getId()).isEqualTo(99L);
        assertThat(calls.get()).isZero();
        verify(ops, never()).setIfAbsent(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void replaysPreUpgradeReceiptForItsOriginalEndpointOnly() throws Exception {
        String cached = new ObjectMapper().writeValueAsString(Result.success(new FakeData(99L, "旧回执")));
        store.put("idem:result:application:42:rid-hit", cached);

        Result<FakeData> original = support("match").execute("application", 42L, "rid-hit", TYPE,
                () -> Result.success(new FakeData(1L, "重复执行")));
        Result<FakeData> other = support("job").execute("application", 42L, "rid-hit", TYPE,
                () -> Result.success(new FakeData(2L, "独立端点")));

        assertThat(original.getData().getId()).isEqualTo(99L);
        assertThat(other.getData().getId()).isEqualTo(2L);
    }

    @Test
    @DisplayName("未命中：占坑 + 执行一次 + 写回执，key/TTL 符合契约")
    void missExecutesOnceAndCaches() {
        AtomicInteger calls = new AtomicInteger();
        support("job").execute("offline-report", 42L, "rid-miss", TYPE,
                () -> Result.success(new FakeData((long) calls.incrementAndGet(), "首次")));

        assertThat(calls.get()).isEqualTo(1);
        assertThat(store).containsKeys("idem:job:offline-report:42:rid-miss",
                "idem:result:job:offline-report:42:rid-miss");

        ArgumentCaptor<Duration> ttl = ArgumentCaptor.forClass(Duration.class);
        verify(ops).setIfAbsent(anyString(), eq("1"), ttl.capture());
        assertThat(ttl.getValue()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    @DisplayName("不带 requestId：直接走业务，零 Redis 交互（向后兼容）")
    void noRequestIdBypassesRedis() {
        AtomicInteger calls = new AtomicInteger();
        IdempotencySupport support = support("job");
        support.execute("offline-report", 42L, null, TYPE,
                () -> Result.success(new FakeData((long) calls.incrementAndGet(), "原路径")));
        support.execute("offline-report", 42L, "   ", TYPE,
                () -> Result.success(new FakeData(2L, "x")));

        assertThat(calls.get()).isEqualTo(1);
        verifyNoInteractions(redis);
    }

    @Test
    @DisplayName("业务失败：释放占坑、不写回执，改正后可用同一 requestId 重试")
    void businessFailureReleasesClaim() {
        support("match").execute("application", 42L, "rid-fail", TYPE, () -> Result.error(400, "参数不对"));

        assertThat(store).doesNotContainKeys("idem:match:application:42:rid-fail",
                "idem:result:match:application:42:rid-fail");
    }

    @Test
    @DisplayName("并发：SETNX 失败后等到首次回执，回放同一份 body 且不执行业务")
    void concurrentWaitsForFirstReceipt() throws Exception {
        String claimKey = "idem:match:application:42:rid-race";
        String resultKey = "idem:result:match:application:42:rid-race";
        String cached = new ObjectMapper().writeValueAsString(Result.success(new FakeData(7L, "并发首次")));
        store.put(claimKey, "1");   // 别人占着坑

        // 第 1 次读（回执优先）未命中，等待循环里第 2 次才读到 —— 这才是并发窗口
        AtomicInteger reads = new AtomicInteger();
        when(ops.get(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            if (resultKey.equals(key)) {
                return reads.incrementAndGet() == 1 ? null : cached;
            }
            return store.get(key);
        });

        AtomicInteger calls = new AtomicInteger();
        Result<FakeData> got = support("match").execute("application", 42L, "rid-race", TYPE, () -> {
            calls.incrementAndGet();
            return Result.success(new FakeData(1L, "不该执行"));
        });

        assertThat(got.getData().getId()).isEqualTo(7L);
        assertThat(calls.get()).isZero();
    }

    @Test
    @DisplayName("跨服务不串：同一 (endpoint,userId,requestId) 在 job 与 match 互不命中")
    void sameRequestIdInTwoServicesDoesNotCollide() {
        // match 先跑并写下了回执
        Result<FakeData> matchResult = support("match").execute("offline-report", 42L, "rid-shared", TYPE,
                () -> Result.success(new FakeData(1L, "match 的结果")));
        assertThat(matchResult.getData().getName()).isEqualTo("match 的结果");

        // job 用同样的 endpoint/userId/requestId：必须自己执行，而不是回放 match 的 body
        AtomicInteger jobCalls = new AtomicInteger();
        Result<FakeData> jobResult = support("job").execute("offline-report", 42L, "rid-shared", TYPE, () -> {
            jobCalls.incrementAndGet();
            return Result.success(new FakeData(2L, "job 的结果"));
        });

        assertThat(jobCalls.get()).isEqualTo(1);
        assertThat(jobResult.getData().getName()).isEqualTo("job 的结果");
        assertThat(store).containsKeys(
                "idem:match:offline-report:42:rid-shared",
                "idem:job:offline-report:42:rid-shared");
    }

    @Test
    @DisplayName("服务名为空直接拒绝构造：空前缀等于把“跨服务不串”静默关掉")
    void blankServiceNameRejected() {
        assertThatThrownBy(() -> new IdempotencySupport(redis, new ObjectMapper(), "  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("serviceName");
    }

    /** 最小可序列化替身（真实 DTO 有 Jackson 需要的 getter/setter）。 */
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
