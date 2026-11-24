package com.smartrecruit.job.cache;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.util.RelevanceMatcher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * T92 任务2：job-service 侧的 Redis 缓存。
 *
 * <p>项目里 4 个服务都引了 {@code spring-boot-starter-data-redis}，但代码<b>零使用</b> ——
 * 本类是第一次真正用上它（没有新增任何依赖）。
 *
 * <p><b>三条铁律</b>：
 * <ol>
 *   <li><b>缓存只能加速，不能改变结论。</b>所有读写都包在 try/catch 里，
 *       Redis 挂了就退化成"没缓存"，绝不能让接口 500 或返回半截数据。
 *       拿不到的时候一律返回 null，调用方按"未命中"处理。</li>
 *   <li><b>写库必须配失效。</b>岗位入库/上下线后要删 {@code job:*} 并 bump
 *       {@code job:pool:version}（推荐缓存在 match-service，靠这个版本号失效）。
 *       只删一半、或者忘了 bump，就会出现"库里岗位变了、页面还是老结果"。</li>
 *   <li><b>key 必须区分口径。</b>推荐缓存的 key 里带 limit 与 perSourceLimit ——
 *       T90 之后"20 条"与"每源 20 条（最多 60）"是两种完全不同的结果，
 *       混在一个 key 下会串。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JobCacheService {

    /**
     * 筛选项：字典类数据，几乎不变（实测 145ms/次）。
     *
     * <p><b>T191 升到 :v2</b>：本单给 {@code FilterOptionsResponse} 追加了 {@code provinces}，
     * 而旧 key 里缓存的是没有这个字段的旧 JSON（TTL 30 分钟，且 T142 起入库不再删它）。
     * 沿用旧 key 的话，反序列化出来的 {@code provinces} 是 null，新前端第一行「省」会空着，
     * 而且靠等 TTL 过期也不可控。换 key 是一次性的、无需遍历删旧 key 的做法。
     *
     * <p><b>T192 升到 :v3</b>：本单又追加了 {@code regionCounts}（原值 → 岗位数）。
     * 理由同上 —— 旧 {@code :v2} 缓存里的对象没有这个字段，反序列化后是 null，
     * 前端会退回内置快照，数字不再随入库更新。旧 key 让它自然过期即可，不用遍历删除。
     */
    public static final String K_FILTER_OPTIONS = "job:filter-options:v3";
    /** 可信度统计：任务1 之后已经很快，这层只是给"多人同时刷统计页"兜底。 */
    public static final String K_CREDIBILITY_STATS = "job:credibility-stats";
    /**
     * T96 任务2：管理端数据质量卡片。三条全库聚合（其中一条 JOIN job_skill），
     * TTL 60 秒 —— 见 JobServiceImpl#dataQuality 的注释（为什么是 Redis 不是本地内存）。
     */
    public static final String K_DATA_QUALITY = "job:data-quality";
    /**
     * 岗位池版本号。推荐结果依赖"库里有哪些岗位"，
     * 岗位一变就 INCR —— match-service 把它拼进自己的缓存 key，
     * 版本一变旧 key 自然读不到（不需要跨服务通知，也不需要遍历删 key）。
     */
    public static final String K_POOL_VERSION = "job:pool:version";

    /** T146 任务2：列表聚合结果缓存前缀。完整 key = 前缀 + 全部影响结果的入参 + poolVersion 的 JSON。 */
    public static final String K_LIST_PREFIX = "job:list:";

    /**
     * T219：管理端「无筛选」列表的 COUNT(*) 结果。
     *
     * <p>profiling 实测这个 count 稳定 1.30~1.36s（连续 9 次），占默认列表端到端耗时的 90%；
     * 而列表宽行 filesort 只有 0.115s、标注数统计只有 0.0016s。根因不是 SQL 写法：
     * {@code innodb_buffer_pool_size=8MB} 装不下 28MB 的 job 表，无条件 count 每次读盘；
     * 带 status 条件只走 1MB 覆盖索引，实测 3.9ms。
     *
     * <p>因此只缓存最贵的这一种口径；带筛选的请求一律回源 —— 既不缓存陈旧结果，
     * 也不让「改了筛选却拿到默认页的数」这种串味有机会发生。
     */
    public static final String K_ADMIN_DEFAULT_COUNT = "job:admin:count:default";

    public static final Duration TTL_FILTER_OPTIONS = Duration.ofMinutes(30);
    public static final Duration TTL_CREDIBILITY_STATS = Duration.ofMinutes(5);
    /** T96：数据质量卡片。60 秒 —— 卡片看的是量级，不需要实时；入库会走 evictOnJobChange 失效。 */
    public static final Duration TTL_DATA_QUALITY = Duration.ofSeconds(60);
    /** T219：管理端默认列表的 total 卡片。与数据质量卡片同档：看量级，不看秒级实时。 */
    public static final Duration TTL_ADMIN_DEFAULT_COUNT = Duration.ofSeconds(60);

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    /** 读缓存。未命中 / Redis 异常 / 反序列化失败 一律返回 null（= 当作没缓存）。 */
    public <T> T get(String key, Class<T> type) {
        try {
            String json = redis.opsForValue().get(key);
            if (json == null || json.isBlank()) {
                return null;
            }
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            log.warn("读缓存失败，按未命中处理：key={}, {}", key, e.getMessage());
            return null;
        }
    }

    /** 泛型读（List/Map 这类带参数类型的结构用）。 */
    public <T> T get(String key, TypeReference<T> ref) {
        try {
            String json = redis.opsForValue().get(key);
            if (json == null || json.isBlank()) {
                return null;
            }
            return objectMapper.readValue(json, ref);
        } catch (Exception e) {
            log.warn("读缓存失败，按未命中处理：key={}, {}", key, e.getMessage());
            return null;
        }
    }

    public void set(String key, Object value, Duration ttl) {
        try {
            redis.opsForValue().set(key, objectMapper.writeValueAsString(value), ttl);
        } catch (Exception e) {
            // 写不进去无所谓：下次照常回源。绝不能因为这个让请求失败。
            log.warn("写缓存失败（不影响本次结果）：key={}, {}", key, e.getMessage());
        }
    }

    /** 岗位数据变了：筛选项、统计、数据质量卡片一起失效。 */
    public void evictOnJobChange() {
        try {
            // T142：**不再**删 K_FILTER_OPTIONS。
            // 原来每轮采集（60~90s 一次）都删它，用户每进一次列表页就要重算全部筛选项
            // （实测冷 240~348ms / 热 6~13ms，等于每次都吃冷启动）。
            // 筛选项是"字典类"数据：新采几个岗位几乎不会改变 行业/城市/经验 的取值集合，
            // 30 分钟 TTL 足够兜住真实变化。
            redis.delete(K_CREDIBILITY_STATS);
            // T96：新采进来一批岗位，卡片上的"1306 条 / JD 覆盖 34.6%"立刻就不对了，
            // 60 秒 TTL 之外必须主动删 —— 否则管理员刚采完数据看到的还是旧数，
            // 会以为采集没生效。
            redis.delete(K_DATA_QUALITY);
            // T219：total 是 T117 聚合口径的卡片数字，岗位一变就不能再拿旧值。
            // 与上面两个 key 共用同一个失效入口，入库/上下线/删除/投稿审核均已调用本方法。
            redis.delete(K_ADMIN_DEFAULT_COUNT);
        } catch (Exception e) {
            log.warn("失效缓存失败（下次回源）：{}", e.getMessage());
        }
    }

    /**
     * 岗位池版本号 +1，返回新值。
     *
     * @return 新版本号；Redis 不可用时返回 {@code null}，调用方据此跳过缓存
     */
    public String bumpPoolVersion() {
        try {
            Long v = redis.opsForValue().increment(K_POOL_VERSION);
            return String.valueOf(v == null ? System.currentTimeMillis() : v);
        } catch (Exception e) {
            log.warn("bump 岗位池版本失败：{}", e.getMessage());
            return null;
        }
    }

    /** 当前版本号（给运维/验收看用）。 */
    public String poolVersion() {
        try {
            String v = redis.opsForValue().get(K_POOL_VERSION);
            return v == null ? "0" : v;
        } catch (Exception e) {
            return "unavailable";
        }
    }

    /** 剩余 TTL（秒），验收时用来确认键真的带过期时间而不是永久驻留。 */
    public Long ttlSeconds(String key) {
        try {
            Long ttl = redis.getExpire(key, TimeUnit.SECONDS);
            return ttl;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * T146 任务2：列表缓存键。
     *
     * <p>必须包含<b>全部</b>影响结果的输入（page/size/keyword/province/city/district/experience/
     * salary/education/industry/companyScale/employerType/credibilityLevel/source/dedupe/sortBy/
     * publishedWithinDays）+ {@code poolVersion}。任何一项不同都必须得到不同的 key
     * —— 否则不同查询会串。
     *
     * <p>用 JSON 序列化这个参数元组：天然处理特殊字符（keyword 里可能含 &/空格），
     * 且"不同元组 → 不同串"由 Jackson 保证，不依赖人工拼分隔符。
     * {@code poolVersion} 变化即换键，旧键靠 TTL 自然过期，无需遍历删除。
     *
     * @param req          列表请求（各字段可能为 null）
     * @param poolVersion  当前岗位池版本号（来自 {@link #K_POOL_VERSION}）
     * @return 形如 {@code job:list:{"p":1,"s":20,...,"pv":"42"}} 的 Redis key
     */
    public String listCacheKey(JobQueryRequest req, String poolVersion) {
        try {
            LinkedHashMap<String, Object> tuple = new LinkedHashMap<>();
            // page/size 先按 JobServiceImpl 的口径归一（不传 = 1 / 10，且下限 1），
            // 否则「不传 page」与「传 page=1」会得到两个 key —— 结果一模一样却是两次回源，
            // 白白少一半命中率。归一后语义相同的请求必然共键。
            tuple.put("p", req.getPage() == null ? 1 : Math.max(1, req.getPage()));
            tuple.put("s", req.getSize() == null ? 10 : Math.max(1, req.getSize()));
            tuple.put("k", blank(req.getKeyword()));
            tuple.put("c", blank(req.getCity()));
            tuple.put("d", blank(req.getDistrict()));
            tuple.put("e", blank(req.getExperience()));
            tuple.put("sa", blank(req.getSalary()));
            tuple.put("ed", blank(req.getEducation()));
            tuple.put("i", blank(req.getIndustry()));
            tuple.put("cs", blank(req.getCompanyScale()));
            tuple.put("et", blank(req.getEmployerType()));
            tuple.put("cl", blank(req.getCredibilityLevel()));
            tuple.put("so", blank(req.getSource()));
            tuple.put("de", req.getDedupe() == null ? "T" : req.getDedupe());
            tuple.put("sb", blank(req.getSortBy()));
            // T191：两个新筛选维度必须进 key，否则「不带时间」与「最近 30 天」、
            // 「未选省」与「广东省」会共用同一份缓存，页面 total 会串。
            // 顺带一提：这两个键一加，所有列表 key 的结构都变了，
            // 于是 T191 的 district 去后缀容错也不会命中旧语义的缓存。
            tuple.put("pr", blank(req.getProvince()));
            tuple.put("pd", req.getPublishedWithinDays() == null ? "" : req.getPublishedWithinDays());
            // T201：三个新参数会改变 WHERE / 排序 / 响应字段，不进 key 就会串：
            // 「不看标记」的管理端请求会命中「带标记」的普通响应，或 title 范围
            // 命中 all 范围的缓存。ks 归一后，"不传"与"传 all"共键（语义相同）。
            RelevanceMatcher.KeywordScope scope =
                    RelevanceMatcher.KeywordScope.from(req.getKeywordScope());
            tuple.put("ks", (scope == null ? RelevanceMatcher.KeywordScope.ALL : scope).value());
            tuple.put("ot", Boolean.TRUE.equals(req.getOnlyTitleMatch()));
            tuple.put("if", Boolean.TRUE.equals(req.getIncludeFiltered()));
            tuple.put("pv", poolVersion);
            return K_LIST_PREFIX + objectMapper.writeValueAsString(tuple);
        } catch (Exception e) {
            // 序列化失败理论上不会发生；兜底层退化为"只用 poolVersion"，最坏是缓存命中率下降，不影响正确性。
            log.warn("列表缓存键构建失败，退化为按版本号缓存：{}", e.getMessage());
            return K_LIST_PREFIX + "fallback:" + poolVersion;
        }
    }

    private static String blank(String v) {
        return (v == null || v.isBlank()) ? "" : v;
    }
}
