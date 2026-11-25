package com.smartrecruit.match.idempotency;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.idempotency.IdempotencySupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.function.Supplier;

/**
 * match-service 的幂等入口（T223：流程已收敛到 {@link IdempotencySupport}）。
 *
 * <p>本类只剩两件事：<b>声明自己是哪个服务</b>（key 前缀 {@code idem:match:}）、
 * <b>把业务回调原样传下去</b>。等待超时、回执 JSON、释放占坑这些语义都在 common 里，
 * 与 job-service 共用同一份实现 —— 之前两份复制各 159 行，改一处要记得改两处。
 *
 * <p>覆盖的接口：{@code POST /api/application}（endpoint = {@code application}）。
 */
@Slf4j
@Service
public class IdempotencyService {

    /** 进 Redis key 前缀。改名等于改 key 契约，跨服务排查日志时会用到。 */
    static final String SERVICE_NAME = "match";

    private final IdempotencySupport support;

    public IdempotencyService(StringRedisTemplate redis, ObjectMapper objectMapper) {
        this.support = new IdempotencySupport(redis, objectMapper, SERVICE_NAME);
    }

    /**
     * @param endpoint  接口名，如 {@code application}
     * @param userId    只能来自 Authorization 头，绝不能取请求体
     * @param requestId 可空；空串/null/空白一律视为"不带"
     * @param action    首次执行的业务动作（业务失败请返回 {@code code != 200}，不要抛了再自己吞）
     */
    public <T> T execute(String endpoint, Long userId, String requestId,
                         TypeReference<T> resultType, Supplier<T> action) {
        return support.execute(endpoint, userId, requestId, resultType, action);
    }

    /** 仅供测试断言 key 前缀（{@code idem:match:}）。 */
    String keyPrefix() {
        return support.keyPrefix();
    }
}
