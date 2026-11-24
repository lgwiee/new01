package com.smartrecruit.admin.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.admin.client.CollectorClient;
import com.smartrecruit.admin.client.JobFeignClient;
import com.smartrecruit.admin.config.CrawlTimingProperties;
import com.smartrecruit.admin.dto.CrawlStartRequest;
import com.smartrecruit.admin.entity.CrawlTask;
import com.smartrecruit.admin.entity.TitleFlagLog;
import com.smartrecruit.admin.mapper.CrawlTaskMapper;
import com.smartrecruit.admin.mapper.TitleFlagLogMapper;
import com.smartrecruit.admin.service.CrawlTaskService;
import com.smartrecruit.admin.service.TitleRuleCache;
import com.smartrecruit.admin.service.TitleRuleEvaluator;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.utils.TitleFilterRule;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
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
     * T216：规则缓存与命中日志写入（同任务同规则由 DB 唯一键聚合）。
     *
     * <p>用字段注入而不是加进构造器：本类现有单测都是按 5 参构造器 new 出来的，
     * 改构造器会一次性打断十几个历史测试；而这两个依赖缺失时按"无规则"降级，
     * 正好与改造前行为一致。
     */
    @Autowired(required = false)
    private TitleRuleCache titleRuleCache;

    @Autowired(required = false)
    private TitleFlagLogMapper titleFlagLogMapper;

    /**
     * T115：详情间隔与批大小的唯一来源。
     *
     * <p>为什么详情间隔要独立于 {@link CrawlStartRequest#getDelayMin()}/{@code delayMax}
     * （那两个是 3–5s 的<b>翻页</b>间隔）：详情接口的风控红线是 15–25s，
     * 两者差着一个量级，混用一个参数迟早会被"顺手调小"调穿。
     */
    private final CrawlTimingProperties timing;

    /**
     * T154：带开关的最小修复 —— 「detail 取数必须与 search 同源」的把关强度。
     *
     * <h3>它到底管什么（别按名字猜，按这句读）</h3>
     * 关掉（{@code false}）= 恢复改造前行为：detail 全失败时任务照样是「成功」、
     * {@code error_message} 也照样是 NULL —— 也就是 T154 要消灭的那条静默路径原样保留。
     * 开着（{@code true}，默认）= detail 有 {@code attempted>0} 却一条 JD 都没拿到时，
     * 任务状态降为「失败」，并把「几条全失败 + 首个原因」写进 {@code crawl_task.error_message}。
     *
     * <h3>为什么不是「换一条取数通道」</h3>
     * 采集端 {@code _fetch_boss_jd()} 里把 {@code boss detail} 写死成子进程（走 session.enc 的
     * 快照 cookie），与 search 走的浏览器活 cookie 不是一套。要真正换通道必须改采集端并重启 8000，
     * 而 T154 工单明确「不要重启采集端」——所以本开关是**可落地的一半**：
     * 先把「静默」变成「有记录、有状态」，等采集端重启窗口再让它去管通道。
     *
     * <p>属性名按工单：{@code job.crawl.detail-via-bridge.enabled}。环境变量覆盖名是
     * {@code JOB_CRAWL_DETAIL_VIA_BRIDGE_ENABLED}（Spring 把 {@code -} 也映射成 {@code _}）。
     */
    @Value("${job.crawl.detail-via-bridge.enabled:true}")
    private boolean detailViaBridgeEnabled;

    /**
     * T158：带 JD 采集改走"采集端批量补"（一次请求里补完这一页的详情）。
     *
     * <h3>开 / 关分别是什么路径</h3>
     * <ul>
     *   <li><b>关（默认）</b>：现状 —— 先拿列表，再在 Java 侧逐条 {@code /api/jobs/detail}，
     *       每条之间等 15~25s，按 5 条一批切成多批。请求数 = 1 + N（N=本页条数）。</li>
     *   <li><b>开</b>：{@code searchPage(..., with_detail=true)} —— 采集端在同一次请求里补完，
     *       请求数 = 1。详情条数、间隔、安全阀规则都由采集端执行，Java 侧只读
     *       {@code pagination.detail} 的 self-report（{@code attempted/ok/failed/aborted}）。</li>
     * </ul>
     *
     * <h3>为什么默认关</h3>
     * 它换掉的是<b>唯一一条真在用</b>的采集主路径。而 T158 前置测量已经证明：
     * 两条路径<b>额度消耗相同</b>（都是 1 列表 + N 详情）、墙钟几乎相同（226s vs 208s），
     * 差别是往返次数 6 → 1。为了"少 5 次本机 HTTP"去默认改主路径，账不划算 ——
     * 所以先做成可回退的开关，等真实对跑给出结论再决定。
     *
     * <p>属性名与 T154 同一个 {@code job.crawl.*} 命名空间（本服务的采集开关都在这里）：
     * 环境变量覆盖名 {@code JOB_CRAWL_DETAIL_VIA_COLLECTOR_ENABLED}。
     */
    @Value("${job.crawl.detail-via-collector.enabled:false}")
    private boolean detailViaCollectorEnabled;

    /**
     * T216：drop 规则的预留开关，默认 false。
     *
     * <p>默认关闭时即使库里出现 {@code action='drop'} 的启用规则，也只记标题命中日志、
     * 照常入库；只有显式打开才真的不入库。当前库里 drop=0 条，
     * 所以默认值下线上行为与改造前逐字一致。
     */
    @Value("${title.filter.enforce:false}")
    private boolean titleFilterEnforce;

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
     * T147：taskId → 额度预占单。
     *
     * <p>为什么放内存而不是加一列 {@code crawl_task.reservation_id}：
     * 加列要改表、要兼容历史行的 NULL、还要在"结算失败"时判断该不该重试 ——
     * 而预占单本身在 job-service 的库里，重启后按 {@code task_ref} 能查到。
     * 这里的 map 只承担"把 start() 拿到的单号交给执行线程"这一件事，
     * 丢了也不影响正确性（丢 = 不退款 = 按预占全额计，方向保守）。
     */
    private final Map<Long, BudgetHold> budgetHolds = new ConcurrentHashMap<>();

    /** 一次预占的单号与预占页数（T147）。 */
    private record BudgetHold(String reservationId, int listReserved, int detailReserved) {
    }

    /**
     * 决策 1：退回/结算额度失败的次数计数。
     *
     * <p>失败时除了 {@code settleBudget} 里的 WARN（不静默），还要能被监控/单测观测到
     * "到底失败了几回"。额度账本最怕的是"悄悄少了一截"——计数让这种异常可被聚合、被报警。
     * 包级可见：同包的补偿单测直接读它做断言。
     */
    AtomicLong budgetRefundFailures = new AtomicLong(0);

    /** 一次任务实际用掉的页数（T147）：列表页按"发起的页请求"计，详情页按"发起的详情请求"计。 */
    private static final class CrawlUsage {
        private int listPages;
        private int detailPages;
    }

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
        // T115：未知字段必须在最前面拦掉。
        // 放在 query/platform 校验之后也行，但"你把 count 写成了 targetCount"是**最根本**的错，
        // 先报它，用户才不会被后面的连带错误（比如按默认条数算出来的页数）带偏。
        request.rejectUnknownFields();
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
            // T115：count<=0 不再被 clamp 悄悄改成 1。
            // 改造前的行为是 clamp(0, 1, 100) = 1 —— 用户写了 0，系统一声不响按 1 条跑，
            // 与"静默走默认值"是同一类错误。上限仍保留 clamp（100 是前端 :max，
            // 超了截到 100 是可解释的；而为 0 或负数没有任何合理解释）。
            if (request.getCount() <= 0) {
                throw new IllegalArgumentException(
                        "count 必须是正整数（当前传的是 " + request.getCount() + "）。"
                                + "想要 5 条就传 {\"count\": 5}；不想指定就别传这个字段，"
                                + "服务端会按默认 " + DEFAULT_TARGET_COUNT + " 条处理");
            }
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

        // T108：「带 JD 采集」原来只放行 BOSS。
        // T119 起猎聘也能逐条打详情（采集端 /api/jobs/detail?platform=liepin&job_id=，
        // SSR 页 JSON-LD 取正文，匿名可抓），所以这里放行 zhipin + liepin；
        // 智联的检索响应本来就带正文，不需要走详情。
        boolean withDetail = Boolean.TRUE.equals(request.getWithDetail());
        boolean detailSupported = "zhipin".equals(platform) || "liepin".equals(platform);
        if (withDetail && !detailSupported) {
            throw new IllegalArgumentException(
                    "「带 JD 采集」仅支持 BOSS 直聘（zhipin）与猎聘（liepin）—— 智联的检索响应本来就带正文，"
                            + "不需要逐条打详情。当前平台：" + platform);
        }

        // T154：把开关的实际取值打进日志 —— 这是"配置真的生效了"唯一的证伪手段
        // （Spring 的宽松绑定不生效时既不报错也不提示，只看进程起来是查不出来的）。
        if (withDetail) {
            log.info("[T154] detail 失败留痕开关：job.crawl.detail-via-bridge.enabled={}"
                            + "（true=detail 全失败→任务标失败且写 error_message；false=恢复改造前的静默）",
                    detailViaBridgeEnabled);
        }

        // T147：先预占额度，再建任务。
        // 顺序不能反 —— 反过来就是"任务已建、额度不足"时留一条永远跑不动的任务行，
        // 而且用户看到的是一个"运行中"却什么都不干的任务。预占失败直接抛，
        // AdminController 会把它翻成 400 + 那句带数字的文案（"今日【BOSS直聘】详情页已用 132/150…"）。
        //
        // T168：平台必须一起传 —— 三个平台是**三本账**（BOSS 60/150、猎聘 120/300、智联 120/150），
        // 不传就会被记到 boss 那本上，于是"抓猎聘"会消耗 BOSS 的风控额度，
        // 昨晚正是这么把 BOSS 挤到一条都跑不了的。
        // 这里传的是采集端的叫法（zhipin/zhilian/liepin），job-service 侧统一归一成规范名。
        int listPagesToReserve = pages;
        int detailPagesToReserve = withDetail ? targetCount : 0;
        BudgetHold hold = reserveBudget(listPagesToReserve, detailPagesToReserve, platform, authorization);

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
        // T108：开关本身也要落库 —— 任务跑完之后，页面刷新/换人来看，
        // 仍然要能回答"这批 JD 是哪次任务抓的、这次任务开没开带 JD"。
        task.setWithDetail(withDetail ? 1 : 0);
        task.setWithJdCount(0);
        task.setStartedAt(LocalDateTime.now());
        task.setCreatedAt(LocalDateTime.now());
        try {
            crawlTaskMapper.insert(task);
        } catch (RuntimeException e) {
            // 任务行没建起来 = 这一批一页都不会抓，所以把刚预占的额度原样退回。
            // 不退回也不会造成超支（方向保守），但会凭空少掉一天额度，用户完全无法解释。
            settleBudget(hold, 0, 0, authorization);
            throw e;
        }

        double delayMin = request.getDelayMin() == null ? 3.0 : request.getDelayMin();
        double delayMax = request.getDelayMax() == null ? 5.0 : request.getDelayMax();

        // 这里刻意不挂 @Transactional：insert 提交后再交给线程，
        // 否则后台线程可能比事务先跑，按 id 查不到刚建的任务。
        Long taskId = task.getId();
        budgetHolds.put(taskId, hold);
        executor.submit(() -> {
            CrawlUsage usage = new CrawlUsage();
            try {
                runTask(taskId, platform, pageSize, targetCount, delayMin, delayMax,
                        withDetail, authorization, usage);
            } finally {
                // T147：结算必须放 finally —— 手动停止、风控中止、异常退出都要退差额。
                // 少退一次，用户第二天就会发现"什么都没干，额度却少了一截"。
                settleBudget(taskId, usage, authorization);
            }
        });

        log.info("采集任务已创建：taskId={}, query={}, city={}, platform={}, 目标={}条, 计划={}页（每页{}条）, 带JD={}, 调用方身份已透传={}",
                taskId, task.getQuery(), task.getCity(), platform, targetCount, pages, pageSize,
                withDetail, authorization != null && !authorization.isBlank());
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
                         double delayMin, double delayMax, boolean withDetail, String authorization,
                         CrawlUsage usage) {
        CrawlTask task = crawlTaskMapper.selectById(taskId);
        if (task == null) {
            log.warn("采集任务不存在，跳过执行：taskId={}", taskId);
            return;
        }

        // 页数在 start() 里算过一次并落库；这里按同一套规则重算，
        // 是为了让执行线程不必信任"刚插进去的那一行"（中途被改过也不影响本次执行）。
        int pages = pagesFor(targetCount, pageSize);

        // T158：本任务走哪条补 JD 的路。两个条件都成立才算"批量补"：
        // 任务本身开了带 JD，且开关打开。开关关掉 = 逐条路径，与 T115 以来逐字一致。
        boolean detailViaCollector = detailViaCollectorEnabled && withDetail;
        if (detailViaCollector) {
            // 与 T154 同一个理由：配置到底有没有生效，只能靠启动/任务日志证伪
            //（宽松绑定写错时既不报错也不提示）。
            log.info("[T158] 带 JD 采集走【采集端批量补】：一次请求补完本页详情，"
                    + "额度按 pagination.detail.attempted 结算（开关 job.crawl.detail-via-collector.enabled=true）");
        }

        int fetched = 0;
        int inserted = 0;
        int duplicated = 0;
        int failed = 0;
        // T108：本轮新增岗位里带 JD 正文的累计条数（可跨页累加）。
        int withJd = 0;
    int backfilledJd = 0;
        // T154：本轮 detail 的尝试/失败总数与「首个失败原因」。
        // 为什么必须单独累计：改造前这三个数只在 enrichAndIngest 里算了 detailOk/detailFailed，
        // 出了批次就丢掉，于是「15 条 detail 全失败」与「没开带 JD」在任务行上长得一模一样。
        int detailAttempted = 0;
        int detailFailed = 0;
        String firstDetailCode = null;
        String firstDetailMessage = null;
        // T108：采集端安全阀的触发原因。非 null 表示"带 JD 采集提前停了"。
        String abortReason = null;

        try {
            for (int page = 1; page <= pages; page++) {
                // 循环一开始就检查：任务可能刚建好就被停掉，
                // 不判的话会白白抓完第一页才停。
                if (cancelled.contains(taskId)) {
                    finish(taskId, CrawlTask.STATUS_STOPPED,
                            targetCount, fetched, inserted, duplicated, failed, withJd, backfilledJd, "任务被手动停止");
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

                // T115：**一律先只拿列表**（with_detail=false）。
                // 改造前带 JD 时这里传的是 true，一次请求要等采集端把 15 条详情全补完
                // （15–25s × 15 ≈ 225–375s），一个 180s 的读超时必然把它打死 —— 那就是 id=73。
                // 现在详情改由下面按批逐条打 /api/jobs/detail：请求次数不变、间隔不变（风险不增），
                // 但每次 HTTP 都很短，且失败只影响一批。
                // T147：**请求发出去了就算一页**，不管返回几条、也不管后面入库成不成功 ——
                // 风控看的是"平台被访问了多少页"，不看这次访问有没有产出。
                // 所以计数必须在调用**之前**：调用抛异常时这一页也已经真实打出去了，
                // 放在之后会把它漏掉（少记 = 多退 = 超支）。
                // T155：这里**只能有一处** ++。改造前 searchPage 前后各有一个，
                // 于是一次采集记 2 页，settleBudget 里 `usage.listPages > hold.listReserved()`
                // 恒成立，每跑一轮都刷「实际用量超过预占，按预占封顶结算」WARN
                //（taskId=97 就是被它刷的）。别再往后补第二个。
                usage.listPages++;

                CollectorClient.PageResult pageResult = collectorClient.searchPage(
                        task.getQuery(), task.getCity(), page, platform, requestCount,
                        detailViaCollector);
                List<Map<String, Object>> items = pageResult.getItems();

                if (items.isEmpty()) {
                    // 该页没数据通常意味着已经翻到末尾（或该城市该关键词库存不足），属于正常结束
                    log.info("采集任务第 {} 页无数据，提前结束：taskId={}（目标 {} 条，已抓 {} 条）",
                            page, taskId, targetCount, fetched);
                    break;
                }
                fetched += items.size();

                if (detailViaCollector) {
                    // ── T158：详情已经在这次请求里补完了，Java 侧只需读 self-report ──
                    if (pageResult.getDetail() == null) {
                        // 开关开了、采集端却没回 pagination.detail：JD 一条都没补，而 attempted=0
                        // 会让"全失败"的判据（attempted>0）失效 —— 静默失败，必须喊出来。
                        log.warn("[T158] 开关已开但采集端没回 pagination.detail（JD 未补录）："
                                        + "taskId={}, page={}, 采集端版本可能早于 T108，考虑把开关关回逐条路径",
                                taskId, page);
                    }
                    int attemptedThisPage = pageResult.getDetailAttempted();
                    int failedThisPage = pageResult.getDetailFailed();
                    // 额度按采集端真实尝试数结算：Java 侧只发了 1 次 HTTP，
                    // 再"逐条 +1"就没有计数点了（少记 = 白花掉的详情额度不被承认）。
                    usage.detailPages += attemptedThisPage;
                    detailAttempted += attemptedThisPage;
                    detailFailed += failedThisPage;
                    if (abortReason == null) {
                        abortReason = pageResult.getAborted();
                    }
                    if (firstDetailCode == null) {
                        firstDetailCode = firstJdErrorOf(items);
                        firstDetailMessage = firstDetailCode == null ? null
                                : "采集端 jd_error（该条未取到正文）";
                    }
                    log.info("[T158] 批量补 JD：taskId={}, page={}, 列表 {} 条, attempted={}, failed={}, "
                                    + "安全阀={}, 读超时=按批量公式",
                            taskId, page, items.size(), attemptedThisPage, failedThisPage,
                            abortReason == null ? "未触发" : abortReason);

                    Map<String, Object> result = ingest(items, authorization, taskId);
                    inserted += intOf(result, "inserted");
                    duplicated += intOf(result, "duplicated");
                    failed += intOf(result, "failed");
                    withJd += intOf(result, "withJd");
                    backfilledJd += intOf(result, "backfilled");
                    updateProgress(taskId, fetched, inserted, duplicated, failed, withJd, backfilledJd);

                    if (abortReason != null) {
                        // 与逐条路径同一条规矩：本页数据已经入库，但绝不再翻下一页。
                        log.warn("带 JD 采集被安全阀中止：taskId={}, page={}, 原因={}",
                                taskId, page, abortReason);
                        break;
                    }
                } else if (!withDetail) {
                    // ── 旧路径：不带详情时一字未改（工单验收第 3 条要求"耗时不变"）──
                    Map<String, Object> result = ingest(items, authorization, taskId);
                    inserted += intOf(result, "inserted");
                    duplicated += intOf(result, "duplicated");
                    failed += intOf(result, "failed");
                    // T108：job-service 会回报"新增里带 JD 的有几条"。
                    // 老版本 job-service 的响应里没有这个键，intOf 返回 0 —— 不会炸，
                    // 只是这一列显示 0，与"确实一条没抓到"看起来一样，属于已知的兼容代价。
                    withJd += intOf(result, "withJd");
            backfilledJd += intOf(result, "backfilled");

                    // 每页都回写进度，前端轮询就能看到实时结果，不用等任务结束
                    updateProgress(taskId, fetched, inserted, duplicated, failed, withJd, backfilledJd);
                } else {
                    // ── T115 新路径：把这一页按 5 条一批切开，逐批补 JD + 入库 ──
                    // 单批最坏 5×25+60 ≈ 185s，任何一次调用都不会撞读超时；
                    // 某批崩了只 failed += 这一批的条数，后面的批照跑（改造前是一崩全崩，0 条入库）。
                    List<List<Map<String, Object>>> batches = partition(items, timing.getDetailBatchSize());
                    boolean stoppedByValve = false;
                    for (int batchNo = 1; batchNo <= batches.size(); batchNo++) {
                        if (cancelled.contains(taskId)) {
                            finish(taskId, CrawlTask.STATUS_STOPPED,
                                    targetCount, fetched, inserted, duplicated, failed, withJd, backfilledJd, "任务被手动停止");
                            return;
                        }

                        BatchOutcome outcome = enrichAndIngest(
                                batches.get(batchNo - 1), authorization, taskId,
                                page, batchNo, batches.size(), platform, usage);

                        inserted += outcome.inserted;
                        duplicated += outcome.duplicated;
                        failed += outcome.failed;
                        withJd += outcome.withJd;
                        backfilledJd += outcome.backfilled;
                        // T154：把本批的 detail 成败并进任务级累计，失败原因只留第一个。
                        detailAttempted += outcome.detailAttempted;
                        detailFailed += outcome.detailFailed;
                        if (firstDetailCode == null && outcome.firstDetailCode != null) {
                            firstDetailCode = outcome.firstDetailCode;
                            firstDetailMessage = outcome.firstDetailMessage;
                        }
                        updateProgress(taskId, fetched, inserted, duplicated, failed, withJd, backfilledJd);

                        if (outcome.abortReason != null) {
                            abortReason = outcome.abortReason;
                            log.warn("带 JD 采集被安全阀中止：taskId={}, page={}, batch={}/{}, 原因={}",
                                    taskId, page, batchNo, batches.size(), outcome.abortReason);
                            // 不能再往下打/翻页：风控状态下继续请求只会把账号问题拖得更严重。
                            stoppedByValve = true;
                            break;
                        }
                    }
                    // 本页最后一批的成功/失败统计已在批内入库，这里只负责跳出外层翻页循环
                    if (stoppedByValve) {
                        break;
                    }
                }

                // 抓满即停：后面的页再抓也是多余的，还多承担一次风控风险
                if (fetched >= targetCount) {
                    log.info("已达到目标条数，提前结束：taskId={}, 目标={}, 已抓={}",
                            taskId, targetCount, fetched);
                    break;
                }

                if (page < pages && cancelled.contains(taskId)) {
                    finish(taskId, CrawlTask.STATUS_STOPPED,
                            targetCount, fetched, inserted, duplicated, failed, withJd, backfilledJd, "任务被手动停止");
                    return;
                }

                if (page < pages) {
                    sleepRandom(delayMin, delayMax);
                }
            }

            String detailNote = detailFailureNote(detailViaBridgeEnabled, withDetail,
                    detailAttempted, detailFailed, withJd, backfilledJd, abortReason,
                    firstDetailCode, firstDetailMessage);
            // 变量名刻意不叫 jdTotallyMissing（与静态方法同名会让人读成"方法调用"）
            boolean jdMissing = detailNote != null
                    && jdTotallyMissing(withDetail, detailAttempted, withJd, backfilledJd);

            if (abortReason != null) {
                // 中止原因必须写进 error_message。
                // 写成"成功"是因为岗位数据确实入库了，但**绝不能把原因吞掉** ——
                // 否则页面上就是一个绿色的"成功 15 条、JD 0 条"，没人知道是风控掐断的。
                // T154：中止若伴随 detail 失败，两条原因都要留 —— 只说"被风控中止"会掩盖
                // "前面 3 条就已经取不到正文"这个更早的信号。
                // T157：这两种要求现在由同一条文案满足 —— detailNote 自己就是
                // "已中止：attempted/ok/failed；采集端原因：<aborted 原文>"。
                // 只有"第一条详情就被掐断"（failed=0）时 detailNote 才是 null，此时退回原句。
                finish(taskId, fetched == 0 ? CrawlTask.STATUS_FAILED : CrawlTask.STATUS_SUCCESS,
                        targetCount, fetched, inserted, duplicated, failed, withJd, backfilledJd,
                        detailNote != null ? detailNote : "带 JD 采集已中止：" + abortReason);
            } else if (jdMissing) {
                // T154：这就是 taskId=97 那条 —— 15 条 detail 全没拿到正文、error_message 却是 NULL。
                // 状态降为"失败"：岗位确实入库了，但这次任务的**唯一目的**（带 JD）一条都没达成，
                // 标成成功等于告诉用户"抓到了"，那是骗人。备注里写清条数与首个原因。
                log.warn("带 JD 采集整体失败（detail 全部未取到 JD）：taskId={}, attempted={}, withJd={}, 首个原因={}",
                        taskId, detailAttempted, withJd, firstDetailCode);
                finish(taskId, CrawlTask.STATUS_FAILED, targetCount, fetched, inserted, duplicated,
                        failed, withJd, backfilledJd, detailNote);
            } else {
                finish(taskId, CrawlTask.STATUS_SUCCESS, targetCount, fetched, inserted, duplicated,
                        failed, withJd, backfilledJd, detailNote);
            }

        } catch (Exception e) {
            log.error("采集任务执行失败：taskId=" + taskId, e);
            finish(taskId, CrawlTask.STATUS_FAILED, targetCount, fetched, inserted, duplicated, failed,
                    withJd, backfilledJd, truncate(messageOf(e), 500));
        } finally {
            cancelled.remove(taskId);
        }
    }

    // ==================== T115：带 JD 的分批执行 ====================

    /**
     * 把一页切成每批 size 条。
     *
     * <p>包级可见（而不是 private）是为了让单测能直接把切分结果钉死：
     * 15 条 / 5 → 3 批；13 条 / 5 → 5、5、3（最后一批允许不满）。
     * 这个"最后一批不满也要照跑"的行为是有意的 —— 丢掉尾巴等于目标 15 条只拿 12 条。
     *
     * @param size 每批条数；&lt;=0 时按 1 处理（不至于死循环，也不会返回空批）
     */
    static <T> List<List<T>> partition(List<T> source, int size) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        int batchSize = Math.max(1, size);
        List<List<T>> batches = new ArrayList<>((source.size() + batchSize - 1) / batchSize);
        for (int i = 0; i < source.size(); i += batchSize) {
            batches.add(new ArrayList<>(source.subList(i, Math.min(i + batchSize, source.size()))));
        }
        return batches;
    }

    // ==================== T154：detail 失败必须留痕 ====================

    /**
     * 本轮"带 JD 采集"的失败备注；{@code null} = 无需备注（开关关闭 / 没开带 JD / 一条没失败）。
     *
     * <p><b>为什么必须返回一串人类可读的话，而不是只改状态</b>：taskId=97 的现场是
     * {@code status=1 / with_jd_count=0 / error_message=NULL} —— 三个字段各自都没说谎，
     * 合起来却在骗人。状态只回答"跑完了没有"，{@code with_jd_count} 只回答"拿到几条"，
     * 只有 {@code error_message} 能回答"为什么一条都没拿到"。所以原因必须落在这里。
     *
     * <p><b>开关关闭时返回 null（严格恢复改造前行为）</b>：T154 工单把"关掉后与现在逐字一致"
     * 写成了开关的定义，所以关闭态就是"连静默也一起恢复"，用于 A/B 对照。生产默认 true。
     *
     * @param enabled       {@code job.crawl.detail-via-bridge.enabled}
     * @param withDetail    本次任务是否开了带 JD 采集
     * @param attempted     本轮真实发出的 detail 请求数
     * @param failed        其中失败数
     * @param withJd        本轮新增岗位里真正带上正文的条数
     * @param aborted       采集端安全阀的触发原因（T157 起参与文案优先级，见 {@link #detailFailureReason}）
     * @param firstCode     首个失败的错误码（可能是采集端回的空码归一成的 UNKNOWN）
     * @param firstMessage  首个失败的错误说明
     */
    static String detailFailureNote(boolean enabled, boolean withDetail, int attempted, int failed,
                                    int withJd, String aborted, String firstCode, String firstMessage) {
        return detailFailureNote(enabled, withDetail, attempted, failed, withJd, 0,
                aborted, firstCode, firstMessage);
    }

    /**
     * T158：带 {@code backfilled} 的重载 —— <b>"老岗位补上了 JD"同样是这次任务的成果</b>。
     *
     * <h3>为什么必须把 backfilled 一起算</h3>
     * 判"这次带 JD 采集是不是彻底失败"原先只看 {@code withJd}（新增行里带 JD 的条数）。
     * 但真实场景里经常是<b>一整页全是重复岗位</b>（同一关键词第二天再跑一次就是这样），
     * 这时 {@code inserted=0 → withJd=0}，而 JD 恰恰全都补进去了（记在 {@code backfilled}）。
     * 旧判据会把这种"干得挺好"的任务标成「失败 / 带 JD 采集失败」—— 正好与事实相反，
     * 而且会让 363 条无 JD 积压的清理工作看起来"越干越失败"。
     */
    static String detailFailureNote(boolean enabled, boolean withDetail, int attempted, int failed,
                                    int withJd, int backfilled, String aborted,
                                    String firstCode, String firstMessage) {
        if (!enabled || !withDetail || attempted <= 0 || failed <= 0) {
            return null;
        }
        boolean abortedNow = aborted != null && !aborted.isBlank();
        boolean totallyMissing = jdTotallyMissing(withDetail, attempted, withJd, backfilled);
        // T157：ok 不另起一个计数器，直接用 attempted - failed 推。
        // 多一个计数器就多一处"忘了 ++"的机会，而 T154 那次翻车翻的正是计数器漏加。
        int ok = Math.max(0, attempted - failed);

        StringBuilder note = new StringBuilder(180);
        note.append(abortedNow ? "带 JD 采集已中止："
                        : totallyMissing ? "带 JD 采集失败：" : "带 JD 采集不完整：")
                .append("detail attempted=").append(attempted)
                .append(", ok=").append(ok)
                .append(", failed=").append(failed).append("；");
        if (!totallyMissing) {
            // 全失败时 withJd 恒为 0，再写一句"新增带 JD 0 条"只是噪音
            note.append("新增带 JD ").append(withJd).append(" 条；");
            if (backfilled > 0) {
                // T158：重复岗位补上的 JD 也要出现在备注里 —— 否则"这一轮到底有没有成果"看不出来
                note.append("老岗位补 JD ").append(backfilled).append(" 条；");
            }
        }
        note.append(detailFailureReason(abortedNow ? aborted : null, firstCode, firstMessage));

        String text = note.toString();
        // 列宽 varchar(500)：与 finish() 里 catch 分支的截断口径一致，超了会被 MySQL 拒写。
        return text.length() <= 480 ? text : text.substring(0, 480) + "…";
    }

    /**
     * 失败原因的三级优先（T157）：安全阀原因 → 首个岗位错误 → 才算 UNKNOWN。
     *
     * <p>为什么是这个顺序：{@code aborted} 是"整批被掐断"的结论级原因，
     * 单条 {@code jd_error} 只是它的一个症状；而 UNKNOWN 是"连症状都没拿到"的兜底，
     * 它排最后才不会把前两者盖掉 —— T157 之前不管拿到什么都没得选，只能一路退到 UNKNOWN。
     *
     * @param aborted      采集端安全阀原文（可为 null）
     * @param firstCode    首个失败岗位的错误码（在管理端流程里它就是该条 item 的 {@code jd_error}）
     * @param firstMessage 首个失败岗位的说明
     */
    static String detailFailureReason(String aborted, String firstCode, String firstMessage) {
        if (aborted != null && !aborted.isBlank()) {
            return "采集端原因：" + aborted.trim();
        }
        String code = firstCode == null || firstCode.isBlank() ? "UNKNOWN" : firstCode.trim();
        if ("UNKNOWN".equalsIgnoreCase(code)) {
            return "采集端未给出原因：" + describeDetailReason(code, firstMessage);
        }
        return "首个岗位错误：" + describeDetailReason(code, firstMessage);
    }

    /**
     * 是不是"一条 JD 都没拿到"（= 这次任务的核心目的完全落空）。
     *
     * <p>三个条件缺一不可：开了带 JD、确实发过 detail、新增里带 JD 的为 0。
     * 少了"确实发过 detail"这一条，"15 条全都没有 security_id 而跳过"会被误判成失败 ——
     * 那种情况是数据源的问题，备注里会有"无 security_id"的批次日志，不该与"取不到正文"混为一谈。
     */
    static boolean jdTotallyMissing(boolean withDetail, int attempted, int withJd) {
        return jdTotallyMissing(withDetail, attempted, withJd, 0);
    }

    /**
     * T158：把"老岗位补到的 JD"也算进成果 —— 判据变成 {@code withJd + backfilled == 0}。
     *
     * <p>少算这一项的直接后果：<b>一页全是重复岗位</b>的任务（第二天重跑同一关键词就是这样）
     * 会被判成「失败」，而它其实把 JD 补齐了。那会让"清理 363 条无 JD 积压"这件事
     * 在任务列表上显示成一串红色失败。
     */
    static boolean jdTotallyMissing(boolean withDetail, int attempted, int withJd, int backfilled) {
        return withDetail && attempted > 0 && withJd + backfilled == 0;
    }

    /**
     * 把"首个失败原因"拼成人话。
     *
     * <p>为什么要专门处理 {@code UNKNOWN}：采集端 {@code api_server.py:230} 在
     * "detail 调用成功但正文不足 80 字符"时返回的 <b>error_code 是空串</b>，
     * 端点再把它写成 {@code "UNKNOWN"}（`{@code err or "UNKNOWN"}`）。
     * 于是调用方拿到的 {@code UNKNOWN} 实际上是"正文过短/为空"，
     * 而不是"不知道什么原因"——这里必须替采集端把这层语义补回来，
     * 否则用户看到的还是那句无用的"未知错误"。
     *
     * <p><b>T157 更正</b>：这里原先写的是"采集端对该情形不回具体错误码"，<b>那句话是错的</b>。
     * 采集端回的是一个<b>空 error_code</b>，空码本身就是答案（正文为空/过短）；
     * 而其他情形（限流/风控/掉登录/HTTP 错误）采集端既回具体码，也写进
     * {@code pagination.detail.aborted} 与每条 item 的 {@code jd_error}。
     * 真正"什么都没拿到"只会发生在 Java 侧把这两个载荷丢掉的时候 —— 而 T157 已经把它们接住了。
     */
    static String describeDetailReason(String code, String message) {
        String c = code == null || code.isBlank() ? "UNKNOWN" : code.trim();
        String m = message == null || message.isBlank() ? "采集端未给出说明" : message.trim();
        if ("UNKNOWN".equalsIgnoreCase(c)) {
            return c + "（" + m + "；该码是采集端把空 error_code 归一化的结果，原义是『正文为空/过短』，不是『原因未知』）";
        }
        return c + "（" + m + "）";
    }

    /**
     * 给一批岗位补 JD，然后把这一批入库（T115）。
     *
     * <h3>失败边界（工单第 2 条）</h3>
     * <ul>
     *   <li><b>补 JD 阶段出错</b>：不丢数据 —— 列表本身是好的，继续入库（JD 缺几条 &lt; 一条岗位都没有）；</li>
     *   <li><b>入库阶段出错</b>：这一批真的没了，{@code failed += 这一批条数}，然后<b>继续下一批</b>。
     *       改造前的写法是一页一入库，一条 SQL 炸了整页 15 条全丢、整个任务变失败；</li>
     *   <li><b>风控 / 掉登录 / 限频</b>：{@link CollectorClient.DetailResult#shouldAbort()} 置位，
     *       把原因带回上层，由上层终止整个任务（但仍先把本批已拿到的列表入库）。</li>
     * </ul>
     *
     * <h3>间隔</h3>
     * 批内两条详情之间等 {@code timing.getDetailDelayMin/MaxSeconds()}（默认 15–25s）——
     * 这是采集端的风控红线，不是可调的性能参数，所以由配置兜住而不是由请求传。
     */
    /** 从 source_url 抽平台岗位 ID（兜底用，口径与 job-service 的 SourceJobIdExtractor 对齐）。 */
    private static String extractJobIdFromUrl(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("/(?:job|a)/([0-9A-Za-z]+)\\.s?html?").matcher(url);
        return m.find() ? m.group(1) : "";
    }
    private BatchOutcome enrichAndIngest(List<Map<String, Object>> batch, String authorization,
                                         Long taskId, int page, int batchNo, int batchTotal, String platform,
                                         CrawlUsage usage) {
        BatchOutcome outcome = new BatchOutcome();
        long startedAt = System.currentTimeMillis();
        int detailOk = 0;
        int detailFailed = 0;
        int skippedNoId = 0;
        boolean first = true;

        try {
            for (Map<String, Object> item : batch) {
                // T119：按平台决定用哪个 ID 打详情。
                //   zhipin → security_id（采集端 BOSS 详情端点只认它）
                //   liepin → source_job_id（bossc 的 item 没有 security_id，T116 已 100% 回填平台岗位 ID）
                // 其它平台没有详情能力，计入 skippedNoId，保持"不静默"。
                String securityId = textOf(item.get("security_id"));
                String platformId = textOf(item.get("source_job_id"));
                boolean isLiepin = "liepin".equalsIgnoreCase(platform);
                if (isLiepin && platformId.isEmpty()) {
                    // 兜底：从 source_url 抽（与 job-service 的 SourceJobIdExtractor 同口径）
                    platformId = extractJobIdFromUrl(textOf(item.get("source_url")));
                }
                boolean usable = isLiepin ? !platformId.isEmpty() : !securityId.isEmpty();
                if (!usable) {
                    skippedNoId++;
                    continue;
                }
                if (!first) {
                    // 第一条不打间隔：刚拿完列表，紧接着打一条详情不算高频。
                    sleepRandom(timing.getDetailDelayMinSeconds(), timing.getDetailDelayMaxSeconds());
                }
                first = false;

                // T147：详情页在**请求发出前**计数（与列表页同一口径）。
                // 打失败也算 —— 那一次访问已经真实发生过，额度不退。
                usage.detailPages++;

                CollectorClient.DetailResult detail = isLiepin
                        ? collectorClient.fetchDetailByPlatform("liepin", platformId)
                        : collectorClient.fetchDetail(securityId);
                outcome.detailAttempted++;
                if (detail.isOk()) {
                    // 键名与采集端 with_detail 路径写的一模一样（description / jd_source），
                    // 这样 job-service 的入库逻辑不用区分"是采集端补的还是管理端补的"。
                    item.put("description", detail.getDescription());
                    item.put("jd_source", "detail");
                    detailOk++;
                } else if (detail.shouldAbort()) {
                    outcome.abortReason = detail.getHumanMessage();
                    // T157：被安全阀掐断的这一条同样是"一次真实发出、没拿到 JD 的请求"，必须计入 failed。
                    // 不计的话 T157 的 ok=attempted-failed 会**虚报**：2 次请求 0 次成功，
                    // 却被写成 attempted=2/ok=1/failed=1 —— 那是新的谎，比不写计数更糟。
                    outcome.detailFailed++;
                    break;
                } else {
                    item.put("jd_error", detail.getErrorCode());
                    detailFailed++;
                    // T154：本批失败数必须同时记到 outcome 上 —— 只在方法内 local 变量里加
                    // 的话，出了批次就丢，"15 条全失败"在任务级永远是 0（第一次实跑就是这么翻车的：
                    // attempted=1/failed=0 → 备注为空 → 状态仍是成功）。
                    outcome.detailFailed++;
                    // T154：只记第一个失败原因 —— 15 条往往同一个原因，
                    // 全记下来会把 error_message 撑爆，而"首个"才是根因。
                    if (outcome.firstDetailCode == null) {
                        outcome.firstDetailCode = detail.getErrorCode();
                        outcome.firstDetailMessage = detail.getHumanMessage();
                    }
                    log.info("单条详情未取到，跳过：taskId={}, batch={}/{}, code={}, 原因={}",
                            taskId, batchNo, batchTotal, detail.getErrorCode(), detail.getHumanMessage());
                }
            }
        } catch (Exception e) {
            // 走到这里说明是"意料之外"的错误（网络抖、解析炸）。
            // 仍然继续入库：把已经拿到的列表丢掉，比"这批 JD 不全"糟得多。
            log.warn("补 JD 阶段异常，本批继续入库：taskId={}, page={}, batch={}/{}",
                    taskId, page, batchNo, batchTotal, e);
        }

        try {
            Map<String, Object> result = ingest(batch, authorization, taskId);
            outcome.inserted = intOf(result, "inserted");
            outcome.duplicated = intOf(result, "duplicated");
            outcome.failed = intOf(result, "failed");
            outcome.withJd = intOf(result, "withJd");
            outcome.backfilled = intOf(result, "backfilled");
        } catch (Exception e) {
            // 入库失败才真的丢数据 —— 按工单口径记满这一批，下一批继续跑。
            outcome.failed = batch.size();
            log.error("分批入库失败，丢弃本批 " + batch.size() + " 条并继续下一批：taskId=" + taskId
                    + ", page=" + page + ", batch=" + batchNo + "/" + batchTotal, e);
        }

        log.info("带 JD 分批：taskId={}, page={}, batch {}/{}, 本批 {} 条, 补到 JD {} 条, 详情失败 {} 条, "
                        + "无 security_id {} 条, 新增 {}, 重复 {}, 失败 {}, 本批耗时 {}s",
                taskId, page, batchNo, batchTotal, batch.size(), detailOk, detailFailed, skippedNoId,
                outcome.inserted, outcome.duplicated, outcome.failed,
                (System.currentTimeMillis() - startedAt) / 1000);

        return outcome;
    }

    /** 一批的执行结果（累计进任务总数用）。 */
    private static class BatchOutcome {
        private int inserted;
        private int duplicated;
        private int failed;
        private int withJd;
        /** T124：本批把 JD 补进已有岗位的条数（判重分支产生）。 */
        private int backfilled;
        /** 非 null = 风控/掉登录/限频，上层要终止整个任务。 */
        private String abortReason;
        // T154：本批真实发出的 detail 请求数与失败数（上层据此写 error_message）。
        private int detailAttempted;
        private int detailFailed;
        /** 本批第一个失败的错误码/说明；没失败时为 null。 */
        private String firstDetailCode;
        private String firstDetailMessage;
    }

    /**
     * 本页第一条带 {@code jd_error} 的岗位错误码（T158）。
     *
     * <p>批量路径下 Java 侧没有 {@code DetailResult} 可读，失败原因只剩两个来源：
     * {@code pagination.detail.aborted}（整批结论）与本字段（单条症状）。
     * 只取第一条 —— 同 T154 的理由：15 条往往同一个原因，全记会把 error_message 撑爆，
     * 而"首个"才是根因。
     */
    static String firstJdErrorOf(List<Map<String, Object>> items) {
        if (items == null) {
            return null;
        }
        for (Map<String, Object> item : items) {
            String code = textOf(item.get("jd_error"));
            if (!code.isEmpty()) {
                return code;
            }
        }
        return null;
    }

    private static String textOf(Object value) {
        if (value == null) {
            return "";
        }
        return String.valueOf(value).trim();
    }

    /** 采集端两种岗位 id 键都出现过：BOSS 是 job_id，T116 起另有 source_job_id。 */
    private static String firstText(Object first, Object fallback) {
        String a = textOf(first);
        return a.isEmpty() ? textOf(fallback) : a;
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
    private Map<String, Object> ingest(List<Map<String, Object>> items, String authorization, Long taskId)
            throws JsonProcessingException {
        List<TitleFilterRule> flagRules = List.of();
        List<TitleFilterRule> dropRules = List.of();
        if (titleRuleCache != null) {
            try {
                flagRules = titleRuleCache.flagRules();
                dropRules = titleRuleCache.dropRules();
            } catch (RuntimeException e) {
                // 缓存层自己已经降级过；这里再兜一层，保证采集链路绝不会因规则读失败而断。
                log.warn("[T216] 标题规则读取异常，按无规则入库：taskId={}, 原因={}", taskId, e.getMessage());
            }
        }

        // 没有任何启用规则：走原路径，连新对象都不多造一个 —— 行为逐字不变。
        if (flagRules.isEmpty() && dropRules.isEmpty()) {
            return doIngest(items, authorization);
        }

        List<Map<String, Object>> toIngest = new ArrayList<>(items.size());
        int skipped = 0;
        for (Map<String, Object> item : items) {
            String title = textOf(item.get("title"));
            TitleRuleEvaluator.Decision decision = TitleRuleEvaluator.evaluate(
                    title, flagRules, dropRules, titleFilterEnforce);
            // 顺序很重要：先记命中，再决定是否入库。
            // 否则 enforce=true 时被 drop 拦下的那几条会 continue 掉，"拦了什么"完全没留痕。
            if (titleFlagLogMapper != null) {
                String sourceJobId = firstText(item.get("job_id"), item.get("source_job_id"));
                for (TitleFilterRule rule : decision.hits()) {
                    try {
                        // 聚合靠 DB 的 UNIQUE(task_id, rule_id)，这里只负责 upsert，
                        // 不在应用层按 taskId 建 Map（那样单行/批量两条路径容易漏记）。
                        titleFlagLogMapper.upsert(new TitleFlagLog(
                                null, taskId, rule.getId(), truncate(rule.getPattern(), 64),
                                rule.getAction(), truncate(sourceJobId, 128), null,
                                truncate(title, 255)));
                    } catch (RuntimeException e) {
                        // 标记是旁路数据：写失败只告警，绝不能让已抓到的岗位丢掉。
                        log.warn("[T216] 标题命中日志写入失败（不影响入库）：taskId={}, ruleId={}, 原因={}",
                                taskId, rule.getId(), e.getMessage());
                    }
                }
            }
            if (decision.skipIngest()) {
                skipped++;
                log.info("[T216] drop 规则命中且 enforce=true，跳过入库：taskId={}, title={}", taskId, title);
                continue;
            }
            toIngest.add(item);
        }
        if (toIngest.isEmpty()) {
            // 只有 enforce=true 且本批全被 drop 命中才会走到；原路径不会收到空数组。
            log.info("[T216] 本批全部被 drop 规则拦下，不调用入库接口：taskId={}, 条数={}", taskId, skipped);
            return Collections.emptyMap();
        }
        return doIngest(toIngest, authorization);
    }

    /** 真正调 job-service 入库；这一段与 T216 之前逐字一致。 */
    private Map<String, Object> doIngest(List<Map<String, Object>> items, String authorization)
            throws JsonProcessingException {
        Map<String, Object> body = new HashMap<>();
        body.put("rawText", objectMapper.writeValueAsString(items));

        Result<Map<String, Object>> result = jobFeignClient.ingest(authorization, body);
        if (result == null || result.getCode() == null || result.getCode() != 200) {
            throw new RuntimeException("入库失败：" + (result == null ? "空响应" : result.getMessage()));
        }
        return result.getData() == null ? Collections.emptyMap() : result.getData();
    }

    private void updateProgress(Long taskId, int fetched, int inserted, int duplicated, int failed,
                                int withJdCount, int backfilledJdCount) {
        crawlTaskMapper.update(null, new LambdaUpdateWrapper<CrawlTask>()
                .eq(CrawlTask::getId, taskId)
                .set(CrawlTask::getFetched, fetched)
                .set(CrawlTask::getInserted, inserted)
                .set(CrawlTask::getDuplicated, duplicated)
                .set(CrawlTask::getFailed, failed)
                .set(CrawlTask::getWithJdCount, withJdCount)
                .set(CrawlTask::getBackfilledJdCount, backfilledJdCount));
    }

    /**
     * 写终态。
     *
     * <p>用 UpdateWrapper 的 set 而不是 updateById：MyBatis-Plus 默认字段策略是
     * NOT_NULL，null 字段不会进 SET 子句——成功时想把上次的失败原因清成 NULL
     * 就清不掉，任务会一直挂着一句过期报错。
     */
    private void finish(Long taskId, int status, int targetCount, int fetched, int inserted,
                        int duplicated, int failed, int withJdCount, int backfilledJdCount, String errorMessage) {
        crawlTaskMapper.update(null, new LambdaUpdateWrapper<CrawlTask>()
                .eq(CrawlTask::getId, taskId)
                .set(CrawlTask::getStatus, status)
                .set(CrawlTask::getFetched, fetched)
                .set(CrawlTask::getInserted, inserted)
                .set(CrawlTask::getDuplicated, duplicated)
                .set(CrawlTask::getFailed, failed)
                .set(CrawlTask::getWithJdCount, withJdCount)
                .set(CrawlTask::getBackfilledJdCount, backfilledJdCount)
                .set(CrawlTask::getErrorMessage, errorMessage)
                .set(CrawlTask::getFinishedAt, LocalDateTime.now()));

        // T101：日志同时给出"目标"与"实际"，这两个数不等是常态（库存不足/风控/末页），
        // 只打实际拉取数会让人以为"设 100 只给了 40"是 bug。
        // T108：带 JD 的条数一并打出来 —— 它是"带 JD 采集到底有没有用"的唯一证据。
        log.info("采集任务结束：taskId={}, status={}, 目标={}条, 实际拉取={}条, 新增={}, 重复={}, 失败={}, 新增带JD={}{}",
                taskId, status, targetCount, fetched, inserted, duplicated, failed, withJdCount,
                errorMessage == null ? "" : ", 备注=" + errorMessage);
    }

    // ==================== T147：每日额度 预占 / 结算 ====================

    /**
     * 预占额度（委托 job-service）。
     *
     * <p><b>为什么额度归 job-service 管</b>：账本、采集入库、回填都在那边，
     * 放在这里就得把"什么算一页（BOSS 15 / 智联 20 / 猎聘 40）"再抄一遍。
     * 两份口径迟早分叉，而分叉的表现是"页面显示还剩 10 页，一提交却被拒"。
     *
     * <p><b>额度服务不可达时直接拒绝启动任务</b>，不"先跑起来再说"：
     * 闸门连不上就放行，等于没有闸门 —— 而这一批会真实消耗平台风控额度。
     *
     * @param platform 采集平台（zhipin/zhilian/liepin）。<b>T168 起必传</b>：
     *                 三个平台是三本账，不传就等于把猎聘的开销记到 BOSS 头上。
     *                 归一（zhipin→boss）由 job-service 侧做，本服务不自带第二套映射表。
     */
    private BudgetHold reserveBudget(int listPages, int detailPages, String platform, String authorization) {
        if (listPages <= 0 && detailPages <= 0) {
            return null;
        }
        Map<String, Object> body = new HashMap<>();
        body.put("platform", platform);
        body.put("listPages", listPages);
        body.put("detailPages", detailPages);
        body.put("purpose", "crawl");

        Result<Map<String, Object>> result;
        try {
            result = jobFeignClient.reserveCrawlBudget(body, authorization);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "提交采集任务前无法预占额度（额度服务不可达，本次采集没有启动）：" + messageOf(e), e);
        }

        if (result == null || result.getCode() == null || result.getCode() != 200) {
            String message = result == null ? null : result.getMessage();
            throw new IllegalArgumentException(message == null || message.isBlank()
                    ? "额度不足，本次采集没有启动（未拿到具体原因）" : message);
        }

        Map<String, Object> data = result.getData() == null ? Collections.emptyMap() : result.getData();
        String reservationId = String.valueOf(data.getOrDefault("reservationId", ""));
        int listReserved = intOf(data, "listPagesReserved");
        int detailReserved = intOf(data, "detailPagesReserved");
        log.info("[T168] 采集任务已预占额度：平台={}, 列表 {} 页（该平台今日剩 {}），详情 {} 页（该平台今日剩 {}），预占单={}",
                platform, listReserved, intOf(data, "listPagesRemaining"),
                detailReserved, intOf(data, "detailPagesRemaining"), reservationId);
        return new BudgetHold(reservationId, listReserved, detailReserved);
    }

    /** 按 taskId 取预占单并结算（结算完即从 map 摘掉，重复调用不会二次退款）。 */
    private void settleBudget(Long taskId, CrawlUsage usage, String authorization) {
        BudgetHold hold = budgetHolds.remove(taskId);
        if (hold == null) {
            return;
        }
        if (usage.listPages > hold.listReserved() || usage.detailPages > hold.detailReserved()) {
            // 实际超过预占：按预占封顶上报，**日志如实写出来**。
            // 直接上报超出的数会被 job-service 判成 BROWSER_REPORT_INVALID 而不退款 ——
            // 那条判据是给"有人改上报数据"用的告警，不该被一个正常的越界路径常态化污染。
            log.warn("[T147] 实际用量超过预占，按预占封顶结算：taskId={}, 列表 {}/{}, 详情 {}/{}",
                    taskId, usage.listPages, hold.listReserved(), usage.detailPages, hold.detailReserved());
        }
        settleBudget(hold, Math.min(usage.listPages, hold.listReserved()),
                Math.min(usage.detailPages, hold.detailReserved()), authorization);
    }

    /**
     * 结算预占单（不抛异常）。
     *
     * <p>结算失败绝不能让"已经入库的岗位"看起来像失败 —— 数据是好的，只是账没对上。
     * 这时额度按<b>预占全额</b>计（job-service 不退款），方向保守：宁可少干活，不可超支。
     */
    private void settleBudget(BudgetHold hold, int listUsed, int detailUsed, String authorization) {
        if (hold == null || hold.reservationId() == null || hold.reservationId().isBlank()) {
            return;
        }
        Map<String, Object> body = new HashMap<>();
        body.put("reservationId", hold.reservationId());
        body.put("listPagesUsed", listUsed);
        body.put("detailPagesUsed", detailUsed);
        try {
            Result<Map<String, Object>> result = jobFeignClient.finishCrawlBudget(body, authorization);
            if (result == null || result.getCode() == null || result.getCode() != 200) {
                budgetRefundFailures.incrementAndGet();
                log.warn("[T147] 额度退回/结算未成功，按预占全额计（不退回）：预占单={}, 原因={}",
                        hold.reservationId(), result == null ? "空响应" : result.getMessage());
                return;
            }
            Map<String, Object> data = result.getData() == null ? Collections.emptyMap() : result.getData();
            log.info("[T147] 额度结算完成：预占单={}, 列表 用 {}/预占 {}（退 {}）, 详情 用 {}/预占 {}（退 {}）, "
                            + "今日剩余 列表 {} / 详情 {}",
                    hold.reservationId(), listUsed, hold.listReserved(), intOf(data, "listPagesRefunded"),
                    detailUsed, hold.detailReserved(), intOf(data, "detailPagesRefunded"),
                    intOf(data, "listPagesRemaining"), intOf(data, "detailPagesRemaining"));
        } catch (Exception e) {
            budgetRefundFailures.incrementAndGet();
            log.warn("[T147] 额度退回/结算异常，按预占全额计（不退回）：预占单={}, 原因={}",
                    hold.reservationId(), messageOf(e));
        }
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
