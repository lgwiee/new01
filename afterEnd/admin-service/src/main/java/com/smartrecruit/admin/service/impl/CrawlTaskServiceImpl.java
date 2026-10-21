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

    @Override
    public CrawlTask start(CrawlStartRequest request, String authorization) {
        if (request.getQuery() == null || request.getQuery().isBlank()) {
            throw new IllegalArgumentException("搜索关键词不能为空");
        }
        int pages = request.getPages() == null ? 1 : Math.max(1, Math.min(request.getPages(), 5));

        String rawPlatform = request.getPlatform();
        String platform = (rawPlatform == null || rawPlatform.isBlank()) ? "zhipin" : rawPlatform;
        if (!ALLOWED_PLATFORMS.contains(platform)) {
            throw new IllegalArgumentException(
                    "不支持的采集平台：" + platform + "，仅支持 zhipin（BOSS 直聘）/ zhilian（智联招聘）/ liepin（猎聘）");
        }

        CrawlTask task = new CrawlTask();
        task.setQuery(request.getQuery().trim());
        task.setCity(request.getCity());
        task.setPlatform(platform);
        task.setPages(pages);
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
        executor.submit(() -> runTask(taskId, platform, delayMin, delayMax, authorization));

        log.info("采集任务已创建：taskId={}, query={}, city={}, pages={}, 调用方身份已透传={}",
                taskId, task.getQuery(), task.getCity(), pages,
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

    private void runTask(Long taskId, String platform, double delayMin, double delayMax, String authorization) {
        CrawlTask task = crawlTaskMapper.selectById(taskId);
        if (task == null) {
            log.warn("采集任务不存在，跳过执行：taskId={}", taskId);
            return;
        }

        int fetched = 0;
        int inserted = 0;
        int duplicated = 0;
        int failed = 0;

        try {
            for (int page = 1; page <= task.getPages(); page++) {
                // 循环一开始就检查：任务可能刚建好就被停掉，
                // 不判的话会白白抓完第一页才停。
                if (cancelled.contains(taskId)) {
                    finish(taskId, CrawlTask.STATUS_STOPPED,
                            fetched, inserted, duplicated, failed, "任务被手动停止");
                    return;
                }

                List<Map<String, Object>> items =
                        collectorClient.searchOnePage(task.getQuery(), task.getCity(), page, platform);

                if (items.isEmpty()) {
                    // 该页没数据通常意味着已经翻到末尾，属于正常结束
                    log.info("采集任务第 {} 页无数据，提前结束：taskId={}", page, taskId);
                    break;
                }
                fetched += items.size();

                Map<String, Object> result = ingest(items, authorization);
                inserted += intOf(result, "inserted");
                duplicated += intOf(result, "duplicated");
                failed += intOf(result, "failed");

                // 每页都回写进度，前端轮询就能看到实时结果，不用等任务结束
                updateProgress(taskId, fetched, inserted, duplicated, failed);

                if (page < task.getPages() && cancelled.contains(taskId)) {
                    finish(taskId, CrawlTask.STATUS_STOPPED,
                            fetched, inserted, duplicated, failed, "任务被手动停止");
                    return;
                }

                if (page < task.getPages()) {
                    sleepRandom(delayMin, delayMax);
                }
            }

            finish(taskId, CrawlTask.STATUS_SUCCESS, fetched, inserted, duplicated, failed, null);

        } catch (Exception e) {
            log.error("采集任务执行失败：taskId=" + taskId, e);
            finish(taskId, CrawlTask.STATUS_FAILED, fetched, inserted, duplicated, failed,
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
    private void finish(Long taskId, int status, int fetched, int inserted,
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

        log.info("采集任务结束：taskId={}, status={}, 拉取={}, 新增={}, 重复={}, 失败={}",
                taskId, status, fetched, inserted, duplicated, failed);
    }

    private void sleepRandom(double min, double max) {
        double lo = Math.max(0.5, Math.min(min, max));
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
