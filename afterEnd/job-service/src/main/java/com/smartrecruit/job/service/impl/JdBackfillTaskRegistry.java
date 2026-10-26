package com.smartrecruit.job.service.impl;

import com.smartrecruit.job.dto.JdBackfillResponse;
import com.smartrecruit.job.dto.JdBackfillTaskStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * 回填任务的进度登记处（T113）。
 *
 * <h3>为什么放内存而不是建表</h3>
 * 这玩意是<b>运维快照</b>，不是业务数据：没人会去查"上周三那次回填跑到第几条"。
 * 建一张 {@code jd_backfill_task} 表要配 SQL 脚本、迁移、清理任务，
 * 而它天然随进程重启失效 —— 代价全在维护侧，收益接近 0。
 * 重启后查不到任务，前端拿 404，点一次"重新回填"即可（接口本身幂等）。
 *
 * <h3>并发模型（只有一个写者）</h3>
 * 采集跑在<b>单线程</b>执行器上（{@code JobIngestServiceImpl} 的 {@code backfillExecutor}），
 * 所以每个任务只有一个线程在写；HTTP 线程只读。读是 {@code synchronized} 的
 * {@link TaskState#snapshot()} —— 拷一份出来再序列化，<b>不把内部 list 直接交出去</b>，
 * 否则 Jackson 边序列化边被追加会抛
 * {@code ConcurrentModificationException}（这种异常只在压力下偶发，最难查）。
 *
 * <h3>上限</h3>
 * 最多保留最近 {@value #MAX_KEPT} 个任务，超出的按创建顺序丢弃。
 * 不设上限就是内存泄漏：一天点 100 次，每次都留一份 items。
 */
@Slf4j
@Component
public class JdBackfillTaskRegistry {

    /** 保留的任务数上限。 */
    public static final int MAX_KEPT = 20;

    private final Map<String, TaskState> tasks = new ConcurrentHashMap<>();
    /** 创建顺序，用于淘汰最老的。 */
    private final Deque<String> order = new ConcurrentLinkedDeque<>();

    /**
     * 新建一个任务并登记。
     *
     * @param total 本批岗位条数（分母，受理时确定）
     */
    public TaskState create(int total) {
        TaskState state = new TaskState(UUID.randomUUID().toString().replace("-", ""), total);
        tasks.put(state.taskId(), state);
        order.addLast(state.taskId());
        while (order.size() > MAX_KEPT) {
            String oldest = order.pollFirst();
            if (oldest != null) {
                tasks.remove(oldest);
                log.debug("[T113] 淘汰过期回填任务 {}", oldest);
            }
        }
        return state;
    }

    /**
     * 建一个<b>不登记</b>的状态对象，给同步入口用。
     *
     * <p>为什么同步入口也要 TaskState：这样"计数与明细"只有一份实现，
     * 同步和异步不会长成两套口径（那是最容易在验收时对不上的地方）。
     * 不登记是因为同步调用方在请求线程里等着结果，不需要（也不该）被轮询到。
     */
    public TaskState newTransient(int total) {
        return new TaskState("sync", total);
    }

    /**
     * 按 id 查任务。
     *
     * @return null = 不存在或已被淘汰（调用方据此回 404）
     */
    public TaskState find(String taskId) {
        return taskId == null ? null : tasks.get(taskId);
    }

    /** 当前在册任务数（测试与排障用）。 */
    public int size() {
        return tasks.size();
    }

    /**
     * 单个任务的实时状态。
     *
     * <p>字段全是 {@code volatile} + 一把 {@code this} 锁：写者只有一个线程，
     * 读者有多个 HTTP 线程，锁的争用可以忽略（每 2 秒几次），换来的是
     * 读到的五个计数<b>永远自洽</b>（不会出现 done=3 而
     * updated+skipped+notFound+failed+markedOffline=2）。
     */
    public static final class TaskState {

        private final String taskId;
        private final int total;
        private final long startedAtMs = System.currentTimeMillis();
        private final List<JdBackfillResponse.Detail> items = new ArrayList<>();
        private final List<String> searchedQueries = new ArrayList<>();

        private String status = JdBackfillTaskStatus.RUNNING;
        private int updated;
        private int skipped;
        private int notFound;
        private int failed;
        /** T123：判为过期并已落库下架的条数。 */
        private int markedOffline;
        private int searchCalls;
        private int detailCalls;
        private String detailMode = "none";
        private String note;
        private Long finishedAtMs;

        /**
         * 上一条明细收口的时间戳（T114 逐条耗时口径的基准）。
         *
         * <p>初值取批次开始时间：这样"第一条"的耗时也是从批次起点算的，
         * 不会出现第一条为 null 或 0 的断层。
         */
        private long lastAddAtMs = startedAtMs;

        TaskState(String taskId, int total) {
            this.taskId = taskId;
            this.total = total;
        }

        public String taskId() {
            return taskId;
        }

        public int total() {
            return total;
        }

        /**
         * 记一条处理结果，并把它归到对应计数里。
         *
         * <p>分类依据是 {@code detail.result} 这个字符串 —— 它就是对外暴露的字段，
         * 用同一份值来计数，能保证"明细里 3 条 notFound"与"计数 notFound=3"
         * 永远一致（分两套映射迟早对不上）。
         */
        synchronized void add(JdBackfillResponse.Detail detail) {
            // T114：逐条的模式与耗时在这里统一补，而不是让 7 个调用点各自传参。
            // 明细有 4 条出口路径（updated/skipped/notFound/failed）、7 个 add 点，
            // 逐个加参数只要漏一个，那类结果的这两个字段就永远是 null —— 而且
            // 单元测试大概率只覆盖最常见的那条路径，漏了也看不出来。
            long now = System.currentTimeMillis();
            detail.setDetailMode(this.detailMode);
            detail.setElapsedMs(now - lastAddAtMs);
            lastAddAtMs = now;

            items.add(detail);
            String result = detail.getResult();
            if (JdBackfillResponse.Detail.RESULT_UPDATED.equals(result)) {
                updated++;
            } else if (JdBackfillResponse.Detail.RESULT_SKIPPED.equals(result)) {
                skipped++;
            } else if (JdBackfillResponse.Detail.RESULT_NOT_FOUND.equals(result)) {
                notFound++;
            } else if (JdBackfillResponse.Detail.RESULT_OFFLINE.equals(result)) {
                // T123：必须单独一支。落进下面的 else 会被算成 failed ——
                // 而那会让"失败"这个本该报警的数字被一批死号拉高，管理员就去查采集端日志了，
                // 日志里却什么都没有（岗位下架不是故障）。
                markedOffline++;
            } else {
                failed++;
            }
        }

        synchronized void noteSearch(String query) {
            searchCalls++;
            searchedQueries.add(query);
        }

        synchronized void noteDetailCall(int count) {
            detailCalls += count;
        }

        synchronized void setDetailMode(String mode) {
            if (mode != null) {
                this.detailMode = mode;
            }
        }

        synchronized void finish(String finalStatus, String finalNote) {
            this.status = finalStatus;
            this.note = finalNote;
            this.finishedAtMs = System.currentTimeMillis();
        }

        /** 已完成条数（= 明细条数）。 */
        synchronized int done() {
            return items.size();
        }

        /** 用过的搜索关键词快照（按发起顺序）。 */
        public synchronized List<String> queriesSnapshot() {
            return new ArrayList<>(searchedQueries);
        }

        synchronized boolean isRunning() {
            return JdBackfillTaskStatus.RUNNING.equals(status);
        }

        /** 拷一份当前状态的快照给 HTTP 线程。<b>返回的 list 是新集合</b>，与内部无关。 */
        public synchronized JdBackfillTaskStatus snapshot() {
            JdBackfillTaskStatus dto = new JdBackfillTaskStatus();
            dto.setTaskId(taskId);
            dto.setStatus(status);
            dto.setTotal(total);
            dto.setDone(items.size());
            dto.setUpdated(updated);
            dto.setSkipped(skipped);
            dto.setNotFound(notFound);
            dto.setFailed(failed);
            dto.setMarkedOffline(markedOffline);
            dto.setItems(new ArrayList<>(items));
            dto.setDetailMode(detailMode);
            dto.setSearchCalls(searchCalls);
            dto.setDetailCalls(detailCalls);
            dto.setStartedAt(toLocal(startedAtMs));
            dto.setFinishedAt(finishedAtMs == null ? null : toLocal(finishedAtMs));
            dto.setElapsedMs((finishedAtMs == null ? System.currentTimeMillis() : finishedAtMs) - startedAtMs);
            dto.setNote(note);
            return dto;
        }
    }

    private static LocalDateTime toLocal(long epochMs) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZoneId.systemDefault());
    }
}
