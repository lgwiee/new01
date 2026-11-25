package com.smartrecruit.common.idempotency;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * T215 写接口幂等的公共实现（T223 从 job-service / match-service 两份复制里收敛到这里）。
 *
 * <p><b>为什么放到 common</b>：两个服务各自有一份逐字相同的 160 行，
 * 改一处语义必须记得改两处 —— 这类"复制粘贴的公共组件"迟早会出现
 * "一个服务修了、另一个没修"的分叉。现在只有这个类负责流程，
 * 两个服务的 {@code IdempotencyService} 只保留自己的<b>服务名</b>与业务回调。
 *
 * <p><b>key 契约</b>（T223 加了服务名，之前只有 {@code 接口:用户:requestId}）：
 * <pre>
 *   占坑：idem:{service}:{endpoint}:{userId}:{requestId}
 *   回执：idem:result:{service}:{endpoint}:{userId}:{requestId}
 * </pre>
 * 服务名进 key 是因为"跨服务共用 Redis"：没有前缀时，job 的
 * {@code offline-report:42:abc} 与 match 的 {@code offline-report:42:abc}
 * （或日后任何撞名的接口）会互相回放对方的 body —— 那比不幂等更糟，
 * 返回的是一份结构不同却 code=200 的 JSON。
 *
 * <p><b>"占坑后等待超时"到底意味着什么</b>（T215 文档里没写清，T223 补上）：
 * <ol>
 *   <li>并发请求 B 的 SETNX 失败（A 已占坑），B 每 50ms 读一次回执，最多 40 次（≈2 秒）；</li>
 *   <li>读到 → 直接回放 A 的 body，B <b>不执行</b>业务；</li>
 *   <li>2 秒内没读到（A 还在执行 / A 执行完发现业务失败释放了占坑 / A 的进程挂了）→
 *       B <b>降级为"重新执行业务"</b>，即 {@code action.get()}，并打一条 WARN；</li>
 *   <li>所以超时的调用方拿到的是<b>自己这次执行的结果</b>，不是 A 的结果。
 *       如果 A 其实成功了只是回执写得慢，B 这一次执行会被<b>业务层去重</b>挡下
 *       （投递 → {@code uk_user_job} 唯一键；标注 → {@code uk_job_user}），
 *       表现为"该岗位已在投递流水线中"这类 400，而<b>不会</b>产生第二条记录。</li>
 * </ol>
 * 换句话说：这一层保证的是"正常情况下同一次请求只执行一次"，
 * <b>不是</b>"任何情况下都不重复执行"；最终不重复由 DB 约束保证。两者缺一不可。
 *
 * <p>其余契约：
 * <ul>
 *   <li>不带 requestId（null/空串/纯空白）→ <b>零 Redis 交互</b>，行为与接入前完全一致；</li>
 *   <li>只缓存 {@code code=200} 的回执；业务失败（400/401/409/429…）释放占坑，
 *       让调用方改正后能用同一个 requestId 重试 —— 否则一次失败把 ID 占满 10 分钟；</li>
 *   <li>业务抛异常同样释放占坑；</li>
 *   <li>Redis 任何异常都吞掉降级到原路径并 WARN：缓存组件不能变成写接口的故障点。</li>
 * </ul>
 */
@Slf4j
public class IdempotencySupport {

    /** 回执与占坑的存活时间。10 分钟覆盖"用户看到报错、手动再点一次"的常见间隔。 */
    public static final Duration DEFAULT_TTL = Duration.ofMinutes(10);

    private static final String K_CLAIM = "idem:";
    private static final String K_RESULT = "idem:result:";
    private static final long WAIT_INTERVAL_MS = 50L;
    private static final int WAIT_MAX_ATTEMPTS = 40;

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final String serviceName;

    /**
     * @param serviceName 服务名，进 key 前缀（如 {@code job} / {@code match}）；
     *                    不为空，构造时校验 —— 空串会把"跨服务不串"这条保证悄悄关掉
     */
    public IdempotencySupport(StringRedisTemplate redis, ObjectMapper objectMapper, String serviceName) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("serviceName 不能为空：幂等 key 必须带服务名前缀");
        }
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.serviceName = serviceName.trim();
    }

    /** 仅供测试/排查：这个实例写入的 key 前缀（{@code idem:match:}）。 */
    public String keyPrefix() {
        return K_CLAIM + serviceName + ":";
    }

    /**
     * @param endpoint   接口名，如 {@code application} / {@code offline-report}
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

        String suffix = serviceName + ":" + endpoint + ":" + userId + ":" + requestId;
        String claimKey = K_CLAIM + suffix;
        String resultKey = K_RESULT + suffix;
        String legacyResultKey = legacyResultKey(endpoint, userId, requestId);

        // ① 回执优先：顺序重复（网络重试、用户双击）在这里直接返回
        T cached = readResult(resultKey, resultType);
        if (cached == null && legacyResultKey != null) {
            cached = readResult(legacyResultKey, resultType);
        }
        if (cached != null) {
            return cached;
        }

        // ② SETNX 占坑
        Boolean acquired;
        try {
            acquired = redis.opsForValue().setIfAbsent(claimKey, "1", DEFAULT_TTL);
        } catch (Exception e) {
            log.warn("[T215] Redis SETNX 失败，本次不启用幂等：key={}, {}", claimKey, e.getMessage());
            return action.get();
        }

        if (Boolean.FALSE.equals(acquired)) {
            // ③ 并发：另一个请求已经占坑但还没写完回执（语义见类注释"等待超时"）
            T waiting = awaitResult(resultKey, resultType);
            if (waiting != null) {
                return waiting;
            }
            log.warn("[T215] 等待幂等回执超时（≈2s），降级为重新执行业务：key={}", claimKey);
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
            if (legacyResultKey != null) {
                saveResult(legacyResultKey, result);
            }
        } else {
            releaseClaim(claimKey);
        }
        return result;
    }

    private String legacyResultKey(String endpoint, Long userId, String requestId) {
        // 只有这两个接口曾使用没有服务名的键。保留升级和回退时的成功回执。
        if (("match".equals(serviceName) && "application".equals(endpoint))
                || ("job".equals(serviceName) && "offline-report".equals(endpoint))) {
            return K_RESULT + endpoint + ":" + userId + ":" + requestId;
        }
        return null;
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
            redis.opsForValue().set(key, objectMapper.writeValueAsString(result), DEFAULT_TTL);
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
