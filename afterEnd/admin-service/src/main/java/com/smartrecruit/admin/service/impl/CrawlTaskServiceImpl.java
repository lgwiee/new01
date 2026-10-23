package com.smartrecruit.admin.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.admin.client.CollectorClient;
import com.smartrecruit.admin.client.JobFeignClient;
import com.smartrecruit.admin.dto.CrawlStartRequest;
import com.smartrecruit.admin.entity.CrawlTask;
import com.smartrecruit.admin.mapper.CrawlTaskMapper;
import com.smartrecruit.admin.service.CrawlTaskService;
import com.smartrecruit.common.result.Result;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 采集任务编排。
 *
 * <p>整体链路：本服务按页调 Python 采集端 → 拿到该页原始 JSON →
 * 转手交给 job-service 的导入接口入库。这么绕一圈而不是直接调
 * job-service 的采集模式，是为了让"停止"真的能停：
 * 页与页之间是本服务的循环在控制，可以在那儿检查停止标记；
 * 如果让 job-service 一次把 5 页抓完，中途就掐不断了。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CrawlTaskServiceImpl implements CrawlTaskService {

    private final CrawlTaskMapper crawlTaskMapper;
    private final CollectorClient collectorClient;
    private final JobFeignClient jobFeignClient;
    private final ObjectMapper objectMapper;

    /**
     * 单线程执行器：同一时刻只跑一个采集任务，后来的排队。
     *
     * <p>这不是图省事的性能妥协，是刻意为之——并发采集是触发 BOSS 风控
     * 最直接的原因，本机就吃过一次 code 36。
     */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "crawl-task");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * 已请求停止的任务 id。
     * 必须是并发集合：标记由 Tomcat 线程写入，由执行线程读取，普通 HashSet 看不到。
     */
    private final Set<Long> cancelled = ConcurrentHashMap.newKeySet();

    /**
     * 允许下发的采集平台白名单。与采集端 {@code /api/jobs/search?platform=} 的取值对齐，
     * 不在其中的一律拒绝（抛 IllegalArgumentException → HTTP 400），不静默回落到默认平台。
     */
    private static final Set<String> ALLOWED_PLATFORMS = Set.of("zhipin", "zhilian", "liepin");

    /**
     * 各平台<b>单页</b>能返回多少条（T101 的核心常量表）。
     *
     * <p>为什么必须写成一张表而不是散落在 if 里：这张表同时被三个地方读 ——
     * ① 把"目标条数"换算成页数；② 每页请求的 count 上限；③ 旧前端只传 pages 时反推目标条数。
     * 三个地方如果各写一套，改一个平台就会只改对一半。
     *
     * <p>数值来源（不是拍脑袋，是读采集端源码 + 历史数据核对出来的）：
     * <ul>
     *   <li>BOSS：{@code BossClient} 列表页固定 15 条/页（{@code crawl_task} 历史 fetched=15×pages 可佐证）；</li>
     *   <li>智联：{@code zhilian_client.py:297} {@code page_size = filters.get("page_size") or 20}；</li>
     *   <li>猎聘：{@code liepin_client.py:137} {@code page_size = filters.get("page_size") or 40}。</li>
     * </ul>
     *
     * <p>前端 {@code SpiderControl.vue} 里有一份同样的对应关系用于显示换算提示，
     * <b>改这里要同步改那边</b>（前端拿不到后端的常量，除非为此单开一个接口，不划算）。
     */
    private static final Map<String, Integer> PLATFORM_PAGE_SIZE = Map.of(
            "zhipin", 15,
            "zhilian", 20,
            "liepin", 40);

    /** 平台不在表里时的单页条数兜底（理论上只可能发生在新增平台但忘了登记）。 */
    private static final int DEFAULT_PAGE_SIZE = 15;

    /** 新默认：用户什么都不说时要 30 条。 */
    private static final int DEFAULT_TARGET_COUNT = 30;

    /** 目标条数上限，与前端 {@code el-input-number :max="100"} 对齐。 */
    private static final int MAX_TARGET_COUNT = 100;

    /** 页数上限。5 页是风控红线（约 75/100/200 条），不要因为"想多抓"就放开。 */
    private static final int MAX_PAGES = 5;

    @Override
    public CrawlTask start(CrawlStartRequest request, String authorization) {
        if (request.getQuery() == null || request.getQuery().isBlank()) {
            throw new IllegalArgumentException("搜索关键词不能为空");
        }
        String rawPlatform = request.getPlatform();
        String platform = (rawPlatform == null || rawPlatform.isBlank()) ? "zhipin" : rawPlatform;
        if (!ALLOWED_PLATFORMS.contains(platform)) {
            throw new IllegalArgumentException(
                    "不支持的采集平台：" + platform + "，仅支持 zhipin（BOSS 直聘）/ zhilian（智联招聘）/ liepin（猎聘）");
        }

        // T101：先定"要多少条"，再由该平台的单页条数换算成页数。
        // 顺序不能反 —— 页数依赖平台，平台还没校验之前算出来的页数一定是错的。
        int pageSize = pageSizeOf(platform);
        int targetCount;
        int pages;
        if (request.getCount() != null) {
            targetCount = clamp(request.getCount(), 1, MAX_TARGET_COUNT);
            pages = pagesFor(targetCount, pageSize);
        } else if (request.getPages() != null) {
            // 旧前端兼容：它只说"5 页"，我们就按该平台单页条数折算成目标条数。
            pages = clamp(request.getPages(), 1, MAX_PAGES);
            targetCount = pages * pageSize;
        } else {
            targetCount = DEFAULT_TARGET_COUNT;
            pages = pagesFor(targetCount, pageSize);
        }

        CrawlTask task = new CrawlTask();
        task.setQuery(request.getQuery().trim());
        task.setCity(request.getCity());
        task.setPlatform(platform);
        task.setPages(pages);
        task.setTargetCount(targetCount);
        task.setStatus(CrawlTask.STATUS_RUNNING);
        task.setFetched(0);
        task.setInserted(0);
        task.setDuplicated(0);
        task.setFailed(0);
        task.setStartedAt(LocalDateTime.now());
        task.setCreatedAt(LocalDateTime.now());
        crawlTaskMapper.insert(task);

        double delayMin = request.getDelayMin() == null ? 3.0 : request.getDelayMin();
        double delayMax = request.getDelayMax() == null ? 5.0 : request.getDelayMax();

        // 这里刻意不挂 @Transactional：insert 提交后再交给线程，
        // 否则后台线程可能比事务先跑，按 id 查不到刚建的任务。
        Long taskId = task.getId();
        executor.submit(() -> runTask(taskId, platform, pageSize, targetCount, delayMin, delayMax, authorization));

        log.info("采集任务已创建：taskId={}, query={}, city={}, platform={}, 目标={}条, 计划={}页（每页{}条）, 调用方身份已透传={}",
                taskId, task.getQuery(), task.getCity(), platform, targetCount, pages, pageSize,
                authorization != null && !authorization.isBlank());
        return task;
    }

    @Override
    public void stop(Long taskId) {
        CrawlTask task = crawlTaskMapper.selectById(taskId);
        if (task == null) {
            throw new RuntimeException("采集任务不存在：" + taskId);
        }
        if (!Objects.equals(task.getStatus(), CrawlTask.STATUS_RUNNING)) {
            throw new RuntimeException("任务已经是「" + task.getStatusText() + "」状态，无法停止");
        }

        cancelled.add(taskId);
        log.info("已请求停止采集任务：taskId={}（当前页处理完才生效）", taskId);
    }

    @Override
    public List<CrawlTask> listTasks() {
        return crawlTaskMapper.selectList(new LambdaQueryWrapper<CrawlTask>()
                .orderByDesc(CrawlTask::getId));
    }

    // ==================== 后台执行 ====================

    private void runTask(Long taskId, String platform, int pageSize, int targetCount,
                         double delayMin, double delayMax, String authorization) {
        CrawlTask task = crawlTaskMapper.selectById(taskId);
        if (task == null) {
            log.warn("采集任务不存在，跳过执行：taskId={}", taskId);
            return;
        }

        // 页数在 start() 里算过一次并落库；这里按同一套规则重算，
        // 是为了让执行线程不必信任"刚插进去的那一行"（中途被改过也不影响本次执行）。
        int pages = pagesFor(targetCount, pageSize);

        int fetched = 0;
        int inserted = 0;
        int duplicated = 0;
        int failed = 0;

        try {
            for (int page = 1; page <= pages; page++) {
                // 循环一开始就检查：任务可能刚建好就被停掉，
                // 不判的话会白白抓完第一页才停。
                if (cancelled.contains(taskId)) {
                    finish(taskId, CrawlTask.STATUS_STOPPED,
                            targetCount, fetched, inserted, duplicated, failed, "任务被手动停止");
                    return;
                }

                // T101：这一页最多还要多少条。
                // 传大了没意义（采集端只会返回平台这一页有的数量），
                // 传小了才是真损失 —— 改造前固定传 15，在猎聘（单页 40）上每页白扔 25 条。
                int remaining = targetCount - fetched;
                if (remaining <= 0) {
                    break;
                }
                int requestCount = Math.min(remaining, pageSize);

                List<Map<String, Object>> items = collectorClient.searchOnePage(
                        task.getQuery(), task.getCity(), page, platform, requestCount);

                if (items.isEmpty()) {
                    // 该页没数据通常意味着已经翻到末尾（或该城市该关键词库存不足），属于正常结束
                    log.info("采集任务第 {} 页无数据，提前结束：taskId={}（目标 {} 条，已抓 {} 条）",
                            page, taskId, targetCount, fetched);
                    break;
                }
                fetched += items.size();

                Map<String, Object> result = ingest(items, authorization);
                inserted += intOf(result, "inserted");
                duplicated += intOf(result, "duplicated");
                failed += intOf(result, "failed");

                // 每页都回写进度，前端轮询就能看到实时结果，不用等任务结束
                updateProgress(taskId, fetched, inserted, duplicated, failed);

                // 抓满即停：后面的页再抓也是多余的，还多承担一次风控风险
                if (fetched >= targetCount) {
                    log.info("已达到目标条数，提前结束：taskId={}, 目标={}, 已抓={}",
                            taskId, targetCount, fetched);
                    break;
                }

                if (page < pages && cancelled.contains(taskId)) {
                    finish(taskId, CrawlTask.STATUS_STOPPED,
                            targetCount, fetched, inserted, duplicated, failed, "任务被手动停止");
                    return;
                }

                if (page < pages) {
                    sleepRandom(delayMin, delayMax);
                }
            }

            finish(taskId, CrawlTask.STATUS_SUCCESS, targetCount, fetched, inserted, duplicated, failed, null);

        } catch (Exception e) {
            log.error("采集任务执行失败：taskId=" + taskId, e);
            finish(taskId, CrawlTask.STATUS_FAILED, targetCount, fetched, inserted, duplicated, failed,
                    truncate(messageOf(e), 500));
        } finally {
            cancelled.remove(taskId);
        }
    }

    /**
     * 把这一页的原始数据交给 job-service 入库。
     *
     * <p>用 rawText 走导入模式，复用那边已有的 URL 去重、字段截断、
     * 技能标签查重逻辑，管理端不用重写一遍这些防御代码。
     *
     * <p><b>为什么要带 authorization（T56）</b>：这里跑在 {@code crawl-task} 后台线程，
     * 不是 Tomcat 请求线程，所以 {@code RequestContextHolder} 里<b>没有</b>当前请求，
     * {@code FeignAuthPropagationInterceptor} 取不到任何头 —— 而
     * {@code POST /api/job/ingest} 已经加了 role=1。不带身份过去，
     * 整个采集链路会在入库这一步被 401 掐死（任务状态直接变"失败"）。
     * 所以由 {@code start()} 在请求线程里把调用者的 Authorization 头抓下来，一路传给这里。
     *
     * <p><b>这不等于"后台任务自动获得管理员权限"</b>：带过来的是发起任务那位用户自己的 token，
     * 下游仍然按 role=1 判定；一个求职者即使绕过页面直接调 {@code /api/admin/spider/start}
     * 也过不了 admin-service 自己的 {@code /api/admin/**} 过滤器。
     *
     * @param authorization 发起请求的原始 Authorization 头；为 null 时下游按匿名处理
     */
    private Map<String, Object> ingest(List<Map<String, Object>> items, String authorization)
            throws JsonProcessingException {
        Map<String, Object> body = new HashMap<>();
        body.put("rawText", objectMapper.writeValueAsString(items));

        Result<Map<String, Object>> result = jobFeignClient.ingest(authorization, body);
        if (result == null || result.getCode() == null || result.getCode() != 200) {
            throw new RuntimeException("入库失败：" + (result == null ? "空响应" : result.getMessage()));
        }
        return result.getData() == null ? Collections.emptyMap() : result.getData();
    }

    private void updateProgress(Long taskId, int fetched, int inserted, int duplicated, int failed) {
        crawlTaskMapper.update(null, new LambdaUpdateWrapper<CrawlTask>()
                .eq(CrawlTask::getId, taskId)
                .set(CrawlTask::getFetched, fetched)
                .set(CrawlTask::getInserted, inserted)
                .set(CrawlTask::getDuplicated, duplicated)
                .set(CrawlTask::getFailed, failed));
    }

    /**
     * 写终态。
     *
     * <p>用 UpdateWrapper 的 set 而不是 updateById：MyBatis-Plus 默认字段策略是
     * NOT_NULL，null 字段不会进 SET 子句——成功时想把上次的失败原因清成 NULL
     * 就清不掉，任务会一直挂着一句过期报错。
     */
    private void finish(Long taskId, int status, int targetCount, int fetched, int inserted,
                        int duplicated, int failed, String errorMessage) {
        crawlTaskMapper.update(null, new LambdaUpdateWrapper<CrawlTask>()
                .eq(CrawlTask::getId, taskId)
                .set(CrawlTask::getStatus, status)
                .set(CrawlTask::getFetched, fetched)
                .set(CrawlTask::getInserted, inserted)
                .set(CrawlTask::getDuplicated, duplicated)
                .set(CrawlTask::getFailed, failed)
                .set(CrawlTask::getErrorMessage, errorMessage)
                .set(CrawlTask::getFinishedAt, LocalDateTime.now()));

        // T101：日志同时给出"目标"与"实际"，这两个数不等是常态（库存不足/风控/末页），
        // 只打实际拉取数会让人以为"设 100 只给了 40"是 bug。
        log.info("采集任务结束：taskId={}, status={}, 目标={}条, 实际拉取={}条, 新增={}, 重复={}, 失败={}",
                taskId, status, targetCount, fetched, inserted, duplicated, failed);
    }

    // ==================== T101：条数 ↔ 页数 的换算 ====================

    /** 该平台单页条数；平台没登记时回落到 15（不抛异常：采集照样能跑，只是换算保守）。 */
    private static int pageSizeOf(String platform) {
        return PLATFORM_PAGE_SIZE.getOrDefault(platform, DEFAULT_PAGE_SIZE);
    }

    /**
     * 目标条数 → 页数：{@code ceil(target / pageSize)}，上限 {@link #MAX_PAGES}。
     *
     * <p>用整数运算 {@code (a + b - 1) / b} 而不是 {@code Math.ceil(a / (double) b)}：
     * 后者要处理浮点，前者对这个取值范围（≤100）永远精确。
     *
     * <p>例子：猎聘（40/页）要 100 条 → (100+39)/40 = 3 页；
     * 智联（20/页）要 30 条 → (30+19)/20 = 2 页；BOSS（15/页）要 30 条 → 2 页。
     */
    private static int pagesFor(int targetCount, int pageSize) {
        int safePageSize = Math.max(1, pageSize);
        int need = (targetCount + safePageSize - 1) / safePageSize;
        return Math.max(1, Math.min(need, MAX_PAGES));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(value, max));
    }

    private void sleepRandom(double min, double max) {        double lo = Math.max(0.5, Math.min(min, max));
        double hi = Math.max(lo, Math.max(min, max));
        long millis = (long) ((lo + Math.random() * (hi - lo)) * 1000);

        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            // 恢复中断标记，让上层能感知到被要求中断
            Thread.currentThread().interrupt();
            throw new RuntimeException("采集任务被中断", e);
        }
    }

    private int intOf(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value instanceof Number number ? number.intValue() : 0;
    }

    private String messageOf(Exception e) {
        String message = e.getMessage();
        return message != null && !message.isBlank() ? message : e.getClass().getSimpleName();
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
