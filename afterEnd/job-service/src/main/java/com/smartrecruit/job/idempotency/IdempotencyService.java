package com.smartrecruit.job.idempotency;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.idempotency.IdempotencySupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.function.Supplier;

/**
 * job-service 的幂等入口（T223：流程已收敛到 {@link IdempotencySupport}）。
 *
 * <p>本类只剩两件事：<b>声明自己是哪个服务</b>（key 前缀 {@code idem:job:}）、
 * <b>把业务回调原样传下去</b>。与 match-service 的同名类共享 common 里的同一份实现。
 *
 * <p>覆盖的接口：{@code POST /api/job/{jobId}/offline-report}（endpoint = {@code offline-report}）。
 * 与投递不同的是，标注在库里本来就有 {@code uk_job_user} 唯一键，
 * 所以"等待超时后重执行业务"那一次最多拿到"已标注"的 400，不会多出一行。
 */
@Slf4j
@Service
public class IdempotencyService {

    /** 进 Redis key 前缀。改名等于改 key 契约，跨服务排查日志时会用到。 */
    static final String SERVICE_NAME = "job";

    private final IdempotencySupport support;

    public IdempotencyService(StringRedisTemplate redis, ObjectMapper objectMapper) {
        this.support = new IdempotencySupport(redis, objectMapper, SERVICE_NAME);
    }

    /**
     * @param endpoint  接口名，如 {@code offline-report}
     * @param userId    只能来自 Authorization 头，绝不能取请求体
     * @param requestId 可空；空串/null/空白一律视为"不带"
     * @param action    首次执行的业务动作（业务失败请返回 {@code code != 200}，不要抛了再自己吞）
     */
    public <T> T execute(String endpoint, Long userId, String requestId,
                         TypeReference<T> resultType, Supplier<T> action) {
        return support.execute(endpoint, userId, requestId, resultType, action);
    }

    /** 仅供测试断言 key 前缀（{@code idem:job:}）。 */
    String keyPrefix() {
        return support.keyPrefix();
    }
}
