package com.smartrecruit.match.task;

import com.smartrecruit.match.cache.RecommendCacheService;
import com.smartrecruit.match.dto.RecommendItem;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.mapper.JobWarmupMapper;
import com.smartrecruit.match.mapper.ResumeWarmupMapper;
import com.smartrecruit.match.service.MatchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * T93 任务1：match-service 启动完成后<b>异步</b>预热推荐计算。
 *
 * <p><b>为什么要做</b>：服务重启后第一次 {@code POST /api/match/recommend} 实测 12.1s
 * （JVM 冷启动 JIT + 892 岗位全量五维打分），第二次命中 Redis 才 89ms。
 * 答辩/演示时第一下点「刷新」就会卡十几秒。本监听器在应用就绪后<b>后台线程</b>里
 * 先把推荐链路跑一遍，把 JIT / 技能关系图 / 岗位技能加载 / Redis 连接都热起来，
 * 用户第一次真实请求就只剩「带用户 token 的 Feign 拉岗 + 已 JIT 热的打分」，通常 <1s。
 *
 * <p><b>不阻塞启动 / 不拖慢 Nacos 注册</b>：{@code ApplicationReadyEvent} 在 Web 服务器起来、
 * Nacos 注册完成之后才发布，本类只是在事件里 {@code new Thread().start()} 然后立刻返回，
 * 主线程不被占用，Nacos 注册时间不受任何影响。
 *
 * <p><b>失败只 WARN</b>：预热任何一步抛异常都被 catch 住打 WARN 并结束，绝不让预热失败
 * 拖垮服务本身（服务可用性优先于「预热是否成功」）。
 *
 * <p><b>走「引擎入口」而非 {@code matchService.recommend(...)} 的原因</b>：
 * {@code recommend} 内部通过 Feign 调 job-service {@code /list} 拉在招岗位，而预热线程里
 * 没有请求上下文、{@code FeignAuthPropagationInterceptor} 带不下去 token，job-service 的
 * 全登录过滤器会 401 导致拉不到岗位、打分循环根本跑不起来（那正是 12s 的主因）。
 * 所以这里直查同源 {@code smart_resume} 库的在招岗位，复用真实的
 * {@link ScoringDataLoader} 与 {@link MatchScoringEngine#score} 跑全量打分——
 * 调用的是与 {@code recommend} <b>完全相同</b>的评分装配与引擎代码，只是把"拉岗位"这一步
 * 从 Feign 换成直查（口径与 {@code WHERE status=1} 一致），数据 100% 真实、零伪造。
 *
 * <p><b>T94 新增：预热把推荐结果写进 Redis</b>。
 * 旧实现只热了 JIT（跑一遍打分就丢），第一个真实用户请求仍要从头算（实测 11.3s）。
 * 现在改调 {@code MatchServiceImpl#doRecommend}（与 {@code recommend} 共用的核心，
 * 只是"岗位从哪来"不同——这里用 {@code JobWarmupMapper.onSaleJobs()} 直查库，
 * 避开了预热线程无 token 导致的 Feign 401），并把结果用与线上<b>完全一致</b>的 key
 * （{@code match:rec:{resumeId}:{poolVersion}:{limit}:{perSourceLimit}}）写进 Redis。
 * 覆盖前端两种口径：{@code perSourceLimit=0}（全局前 20）与 {@code perSourceLimit=20}（每源前 20）。
 * 验收（T94 原始口径，T95 扩展）：重启后<b>第一条</b> {@code /recommend} 直接命中缓存（&lt;300ms），
 * 且 {@code redis-cli KEYS 'match:*'} 在<b>没有任何用户请求前</b>就能看到
 * <b>所有</b>已解析简历的键（每个简历 2 个：perSourceLimit=0 与 20；
 * 当前 parse_status=1 共 2 份 ⇒ 4 个键）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MatchWarmupListener implements ApplicationListener<ApplicationReadyEvent> {

    private final ResumeWarmupMapper resumeWarmupMapper;
    private final JobWarmupMapper jobWarmupMapper;
    private final MatchService matchService;
    private final RecommendCacheService recommendCache;

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        log.info("WARMUP begin");
        // 后台线程异步执行，主线程（含 Nacos 注册）不受影响。
        new Thread(this::warmup, "match-warmup").start();
    }

    private void warmup() {
        long start = System.currentTimeMillis();
        try {
            // 1) 全部已解析简历（真实数据）。T95 起不再只取第一份 —— demo 用户用的是
            //    resumeId=20，T94 只预热 resumeId=1 导致它的首个 recommend 仍冷算。
            //    最多取「最近创建的 5 份」(ORDER BY created_at DESC)，超出部分日志提示跳过，
            //    避免以后简历多了把启动拖慢。
            int totalParsed = resumeWarmupMapper.countParsedResumes();
            List<ResumeDTO> resumes = resumeWarmupMapper.recentParsedResumes(5);
            if (resumes == null || resumes.isEmpty()) {
                log.info("WARMUP skipped: 库里没有已解析简历 (parse_status=1)");
                return;
            }
            int skipped = Math.max(0, totalParsed - resumes.size());
            if (skipped > 0) {
                log.info("WARMUP 已解析简历共 {} 份，超出 5 份上限，仅预热最近创建的 5 份，跳过 {} 份",
                        totalParsed, skipped);
            }

            // 2) 在招岗位（真实数据，与 /list 的 status=1 口径一致）。
            List<JobDetailDTO> jobs = jobWarmupMapper.onSaleJobs();
            if (jobs == null || jobs.isEmpty()) {
                log.info("WARMUP skipped: 库里没有在招岗位 (status=1)");
                return;
            }

            // 3) 池版本号（与线上 recommend 的 cacheKey 同源）。
            //    Redis 不可用时为 null，这时只热 JIT、不写缓存（与线上降级一致）。
            String poolVersion = recommendCache.poolVersion();

            // 4) T94→T95：逐份简历预热推荐缓存。每份写两个 key（perSourceLimit=0 与 20），
            //    覆盖前端两种口径，确保<b>任意</b>已解析简历的首个 recommend 都命中缓存、不再重算。
            //    复用与线上逐字节一致的推荐核心（召回→重排→排序→截断），JIT / 关系图 /
            //    岗位技能 / 打分链路也都热起来。单份失败不影响其他份 / 不影响服务可用。
            int[][] specs = {{20, 0}, {20, 20}};
            int warmed = 0;
            for (ResumeDTO resume : resumes) {
                for (int[] spec : specs) {
                    int limit = spec[0];
                    int perSourceLimit = spec[1];
                    String key = recommendCache.buildKey(resume.getId(), poolVersion, limit, perSourceLimit);
                    try {
                        List<RecommendItem> items = matchService.doRecommend(resume, jobs, limit, perSourceLimit);
                        // 已经命中（理论上首启不会）则不覆盖；poolVersion 为 null 时不写（Redis 不可用）。
                        if (poolVersion != null && recommendCache.get(key) == null) {
                            recommendCache.set(key, items);
                        }
                        warmed++;
                        log.info("WARMUP 预热推荐缓存：resumeId={} key={} ({} 条, limit={}, perSourceLimit={})",
                                resume.getId(), key, items.size(), limit, perSourceLimit);
                    } catch (Exception e) {
                        // 单组失败不影响该简历的另一组 / 其他简历 / 服务可用。
                        log.warn("WARMUP 预热单组失败 resumeId={} key={}: {}", resume.getId(), key, e.getMessage());
                    }
                }
            }

            long elapsed = System.currentTimeMillis() - start;
            log.info("WARMUP done in {}ms (resumes={}, skipped={}, warmedKeys={}, poolVersion={}, onSaleJobs={})",
                    elapsed, resumes.size(), skipped, warmed, poolVersion, jobs.size());
        } catch (Exception e) {
            // 预热失败绝不能影响服务可用：降级为 WARN，不抛、不阻断。
            log.warn("WARMUP 预热失败（不影响服务可用）：{}", e.getMessage(), e);
        }
    }
}
