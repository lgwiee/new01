package com.smartrecruit.match.cache;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.match.dto.RecommendItem;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * T92 任务2：推荐结果缓存（match-service 侧）。
 *
 * <p><b>为什么推荐这条最该缓存</b>：实测 2020ms/次 —— 它要把全库在招岗位拉出来
 * 逐条打五维分再排序。同一个用户反复点"智能匹配"，岗位池没变的时候结果完全一样，
 * 每次都重算纯属浪费。
 *
 * <p><b>key 为什么长这样</b>
 * {@code match:rec:{resumeId}:{poolVersion}:{limit}:{perSourceLimit}}
 * <ul>
 *   <li>{@code poolVersion} —— job-service 在岗位入库/上下线时 INCR 的计数器。
 *       它是"岗位池有没有变"的唯一判据。没有它，用户采完一批新岗位还看到旧推荐
 *       （验收里"入库一条后推荐必须立即变化"就是考这个）。</li>
 *   <li>{@code limit} 与 {@code perSourceLimit} —— <b>必须两个都在</b>。
 *       T90 之后 perSourceLimit=20 表示"每源各取 20、最多 60 条"，
 *       与"全局前 20"是两种完全不同的口径。只带 limit 的话，
 *       前端两种调用会互相读到对方的结果 —— 表现为"切个筛选，条数怪怪的"，很难查。</li>
 * </ul>
 *
 * <p><b>失效策略</b>：不删 key，靠 poolVersion 变化让旧 key 自然读不到
 * （旧 key 会在 TTL 到期后被 Redis 回收）。
 * 这样不用跨服务通知，也不用遍历删 key —— 服务之间没有额外耦合。
 *
 * <p><b>Redis 挂了怎么办</b>：所有操作都吞异常。拿不到版本号就不缓存（直接算），
 * 绝不因为缓存组件不可用让推荐接口失败。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecommendCacheService {

    public static final String K_PREFIX = "match:rec:";
    /** 与 job-service 的 JobCacheService#K_POOL_VERSION 保持同名：跨服务共享的约定。 */
    public static final String K_POOL_VERSION = "job:pool:version";

    public static final Duration TTL_RECOMMEND = Duration.ofMinutes(10);

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    /**
     * 当前岗位池版本号。
     *
     * @return 版本号字符串；<b>Redis 不可用返回 null</b>，调用方据此跳过缓存
     */
    public String poolVersion() {
        try {
            String v = redis.opsForValue().get(K_POOL_VERSION);
            return v == null ? "0" : v;
        } catch (Exception e) {
            log.warn("读岗位池版本失败，本次不缓存：{}", e.getMessage());
            return null;
        }
    }

    public String buildKey(Long resumeId, String poolVersion, int limit, int perSourceLimit) {
        return K_PREFIX + resumeId + ":" + poolVersion + ":" + limit + ":" + perSourceLimit;
    }

    /** 读缓存。未命中或异常一律 null（= 当作没缓存，回源重算）。 */
    public List<RecommendItem> get(String key) {
        try {
            String json = redis.opsForValue().get(key);
            if (json == null || json.isBlank()) {
                return null;
            }
            return objectMapper.readValue(json, new TypeReference<List<RecommendItem>>() { });
        } catch (Exception e) {
            log.warn("读推荐缓存失败，按未命中处理：key={}, {}", key, e.getMessage());
            return null;
        }
    }

    public void set(String key, List<RecommendItem> items) {
        try {
            redis.opsForValue().set(key, objectMapper.writeValueAsString(items), TTL_RECOMMEND);
        } catch (Exception e) {
            log.warn("写推荐缓存失败（不影响本次结果）：key={}, {}", key, e.getMessage());
        }
    }

    /** 剩余 TTL（秒），验收时确认键带过期时间。 */
    public Long ttlSeconds(String key) {
        try {
            return redis.getExpire(key, TimeUnit.SECONDS);
        } catch (Exception e) {
            return null;
        }
    }
}
