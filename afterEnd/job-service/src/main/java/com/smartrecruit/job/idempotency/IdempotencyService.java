package com.smartrecruit.job.idempotency;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * T215：写接口的请求幂等（Redis SETNX + 结果回执）。
 *
 * <p>契约（与 job-service 的同名类保持一致）：
 * <ul>
 *   <li>key = {@code idem:{接口}:{userId}:{requestId}}，结果 = {@code idem:result:...}，TTL 10 分钟；</li>
 *   <li>不带 requestId 时<b>零 Redis 交互</b>直接走原路径 —— 这是向后兼容的硬要求；</li>
 *   <li>命中回执直接返回首次的 {@link Result} JSON，body 逐字一致，不再执行业务动作；</li>
 *   <li>只缓存 {@code code=200} 的结果。业务失败（400/401/429…）释放占坑，
 *       让调用方改正后能用同一个 requestId 重试 —— 否则一次失败会把 ID 占满 10 分钟；</li>
 *   <li>Redis 不可用时吞异常降级到原路径：缓存组件不能变成写接口的故障点。</li>
 * </ul>
 *
 * <p>并发窗口：SETNX 失败但首次结果还没写入时，短等最多 2 秒再读回执；
 * 仍拿不到就降级执行业务。两个写接口本身都有业务层去重兜底，不会因此产生第二条记录。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IdempotencyService {

    public static final Duration TTL = Duration.ofMinutes(10);

    private static final String K_CLAIM = "idem:";
    private static final String K_RESULT = "idem:result:";
    private static final long WAIT_INTERVAL_MS = 50L;
    private static final int WAIT_MAX_ATTEMPTS = 40;

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    /**
     * @param endpoint   接口名，如 {@code offline-report}
     * @param userId     只能来自 Authorization 头，绝不能取请求体
     * @param requestId  可空；空串/null/空白一律视为"不带"
     * @param resultType 具体返回类型，用于把回执反序列化回原来的 body
     * @param action     首次执行的业务动作
     */
    public <T> T execute(String endpoint, Long userId, String requestId,
                         TypeReference<T> resultType, Supplier<T> action) {
        if (requestId == null || requestId.isBlank()) {
            return action.get();
        }

        String suffix = endpoint + ":" + userId + ":" + requestId;
        String claimKey = K_CLAIM + suffix;
        String resultKey = K_RESULT + suffix;

        // ① 回执优先：顺序重复（网络重试、用户双击）在这里直接返回
        T cached = readResult(resultKey, resultType);
        if (cached != null) {
            return cached;
        }

        // ② SETNX 占坑
        Boolean acquired;
        try {
            acquired = redis.opsForValue().setIfAbsent(claimKey, "1", TTL);
        } catch (Exception e) {
            log.warn("[T215] Redis SETNX 失败，本次不启用幂等：key={}, {}", claimKey, e.getMessage());
            return action.get();
        }

        if (Boolean.FALSE.equals(acquired)) {
            // ③ 并发：另一个请求已经占坑但还没写完回执
            T waiting = awaitResult(resultKey, resultType);
            if (waiting != null) {
                return waiting;
            }
            log.warn("[T215] 等待幂等回执超时，降级执行原逻辑：key={}", claimKey);
            return action.get();
        }
        if (acquired == null) {
            // Redis 返回 null（极少见）：不当作"别人占着"，按不可用降级
            log.warn("[T215] Redis SETNX 返回 null，本次不启用幂等：key={}", claimKey);
            return action.get();
        }

        // ④ 首次执行：异常或业务失败都不该把 requestId 占死
        T result;
        try {
            result = action.get();
        } catch (RuntimeException e) {
            releaseClaim(claimKey);
            throw e;
        }
        if (isSuccess(result)) {
            saveResult(resultKey, result);
        } else {
            releaseClaim(claimKey);
        }
        return result;
    }

    private <T> T readResult(String key, TypeReference<T> type) {
        try {
            String json = redis.opsForValue().get(key);
            if (json == null || json.isBlank()) {
                return null;
            }
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            log.warn("[T215] 读幂等回执失败，按未命中处理：key={}, {}", key, e.getMessage());
            return null;
        }
    }

    private <T> T awaitResult(String key, TypeReference<T> type) {
        for (int i = 0; i < WAIT_MAX_ATTEMPTS; i++) {
            T hit = readResult(key, type);
            if (hit != null) {
                return hit;
            }
            try {
                Thread.sleep(WAIT_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    @SuppressWarnings("rawtypes")
    private boolean isSuccess(Object result) {
        return result instanceof Result
                && ResultCode.SUCCESS.getCode().equals(((Result) result).getCode());
    }

    private void saveResult(String key, Object result) {
        try {
            redis.opsForValue().set(key, objectMapper.writeValueAsString(result), TTL);
        } catch (Exception e) {
            log.warn("[T215] 写幂等回执失败：key={}, {}", key, e.getMessage());
        }
    }

    private void releaseClaim(String key) {
        try {
            redis.delete(key);
        } catch (Exception e) {
            log.warn("[T215] 释放幂等占坑失败：key={}, {}", key, e.getMessage());
        }
    }
}
