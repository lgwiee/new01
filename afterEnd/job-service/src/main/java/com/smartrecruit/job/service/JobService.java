package com.smartrecruit.job.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.smartrecruit.job.company.CompanyVerification;
import com.smartrecruit.job.dto.CredibilityReportResponse;
import com.smartrecruit.job.dto.CredibilityStatsResponse;
import com.smartrecruit.job.dto.DataQualityResponse;
import com.smartrecruit.job.dto.CompanyVerifyBatchResponse;
import com.smartrecruit.job.dto.CompanyVerifyQuotaResponse;
import com.smartrecruit.job.dto.CompanyVerifyRequest;
import com.smartrecruit.job.dto.EmployerStatsResponse;
import com.smartrecruit.job.dto.FilterOptionsResponse;
import com.smartrecruit.job.dto.FreshnessStatsResponse;
import com.smartrecruit.job.dto.JobDetailResponse;
import com.smartrecruit.job.dto.JobListItemVO;
import com.smartrecruit.job.dto.JobListPageVO;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.entity.Job;

import java.util.List;
import java.util.Map;

public interface JobService {

    /**
     * 求职端岗位列表（T91 起返回瘦身 VO，不含 rawText —— 详见 {@link JobListItemVO}）。
     *
     * <p><b>T117 起多了"展示层聚合"</b>：{@code request.dedupe} 默认 true 时，
     * 同 {@code (source,title,company_name,city)} 的重复岗位合并成一张卡，
     * {@code total} 变为卡片数、{@code rawTotal} 给出聚合前行数。
     * 传 false 时行为与改前逐字一致（回退开关）。
     *
     * <p>详情 / 匹配 / 投递接口不受影响 —— 它们按 job id 精确操作，
     * 拿到的永远是真实行，不是卡片。
     */
    JobListPageVO searchJobs(JobQueryRequest request);

    /**
     * 岗位详情。
     *
     * <p><b>T78 §0-2（R4-1）起带状态收紧</b>：仅当该岗位 {@code status=1}
     * <b>或</b> {@code adminPreview=true} 时才返回；否则与"岗位不存在"返回同一个错误
     * （不泄露"存在但未审"）。
     *
     * @param adminPreview 调用者是不是管理员（由 Controller 从 token 的 role 解析后传入）。
     *                     管理端要能预览待审 / 已下架的岗位，所以管理员走同一条检查的"放行"分支，
     *                     而不是绕过方法 —— 检查只有一处，就不会出现"预览路径漏判"。
     */
    JobDetailResponse getJobDetail(Long jobId, boolean adminPreview);

    /**
     * 筛选下拉选项：在招岗位里 city / experience / education 等字段的去重取值。
     *
     * <p>此前前端 JobList.vue 在调这个接口，后端不存在，导致筛选标签一整排是空的。
     */
    FilterOptionsResponse filterOptions();

    /** 管理端岗位列表：与求职端的区别是不限定 status=1，可按状态筛选。 */
    IPage<Job> adminList(JobQueryRequest request);

    /** 删除岗位，同时清掉 job_skill 关联，避免留下孤儿数据。 */
    void deleteJob(Long jobId);

    /**
     * 岗位上下线：1=上线, 0=下线（T102 起带原因）。
     *
     * <p>下架时写 {@code offline_at=NOW() + offline_reason}（不传原因记 {@code manual}）；
     * 上线时把这两个字段清空并把 {@code miss_count} 归零 ——
     * 归零是为了"恢复后若再次 404，从 1 重新数"，否则恢复出来的岗位
     * 会在下一次上报里立刻又被判下架。
     */
    void updateStatus(Long jobId, Integer status, String reason);

    /**
     * 采集器上报"这一条打不开了"（T102 / 任务2-2）。
     *
     * <p>动作：{@code miss_count + 1}；当 {@code miss_count >= 3} 且当前在招时，
     * 置 {@code status=0, offline_at=NOW(), offline_reason=detail_404 或上报值}。
     *
     * <p><b>为什么不一次 404 就下架</b>：平台抽风、网络超时、登录态抖动都会造成单次 404。
     * 连中三次才判定，是"宁可晚一点下架，也别误杀在招岗位"。
     *
     * @return 上报后的状态快照（missCount / 是否已下架），给采集器一份即时回执
     */
    Map<String, Object> reportMiss(Long jobId, String reason);

    /**
     * 采集器上报"这一条还在"（T102 / 任务2-1）。
     *
     * <p>动作：{@code last_seen_at=NOW(), miss_count=0}。<b>不改 status</b> ——
     * 已下架的岗位不会因为"又能打开了"自动复活，那是人来决定的（任务2-4）。
     *
     * @return {@code {jobId, lastSeenAt, missCount, status}}
     */
    Map<String, Object> reportSeen(Long jobId);

    /**
     * 每日扫描：把超过 {@code days} 天没在任何列表里出现的在招岗位标记为下架（T102 / 任务2-3）。
     *
     * <p>只改 {@code status=1} 的行，原因固定 {@code not_in_list_7d}。
     * 可重复执行：已经下架的不会再命中。
     *
     * <p><b>T162 起带比例护栏</b>：候选占在招比例超过
     * {@code app.job.offline-sweep.max-ratio}（默认 0.3）时<b>拒绝执行</b>并抛
     * {@code OfflineSweepGuardException}，{@code force=true} 才越过。
     * 沿用 T16 的一条原则 —— <b>破坏性动作的闸门只能有一道</b>：
     * 所以原来那个一参版本的签名<b>直接删掉</b>了，而不是留着做重载，
     * 否则它就是一条"能绕过护栏"的公开入口。
     *
     * <p><b>关于 candidates 与 offline 不相等</b>：{@code candidates} 是全量候选数（护栏分子），
     * 而单轮最多处理 {@code STALE_BATCH_LIMIT} 条，差额体现在返回值的 {@code remaining} 上 ——
     * 多轮才能扫完，这是刻意保留的上限（一次锁太多行会拖慢列表查询）。
     *
     * @param days    天数阈值（默认 7）
     * @param force   true = 越过比例护栏（只在确认"采集停了而岗位其实还在"时使用）
     * @param trigger 触发方式，写进审计日志：{@code cron} / {@code manual}
     * @return {@code {days, candidates, totalActive, ratio, offline, force, trigger, batchLimit, remaining}}
     * @throws com.smartrecruit.job.exception.OfflineSweepGuardException 比例越线且未 force
     */
    Map<String, Object> offlineStaleJobs(int days, boolean force, String trigger);

    /**
     * T162：下架扫描的<b>只读预览</b>（dry-run）。
     *
     * <p>返回 {@code {days, candidates, totalActive, ratio, bySource, sample, maxRatio, wouldBeRejected}}，
     * 与真正执行用的是<b>同一组 SQL</b> —— 预览说 1565，真跑就一定是 1565。
     *
     * <p><b>不写库，也不动缓存</b>：连 {@code evictOnJobChange} 都不调。
     * 预览被设计成"随时可以按"的按钮，如果它会清缓存，按一次就等于让全站列表重建一次，
     * 那它就不再是无副作用的观察手段了。
     *
     * @param days 天数阈值（默认 7）
     */
    Map<String, Object> previewOfflineSweep(int days);

    /** 岗位类型分布（饼图数据）。 */
    List<Map<String, Object>> typeDistribution();

    List<Map<String, Object>> industryDistribution();

    /** 采集概况：今日、本周、来源数、成功率。 */
    Map<String, Object> crawlSummary();

    /** 最近 days 天每天的入库量（趋势图数据）。 */
    List<Map<String, Object>> crawlStats(int days);

    // ==================== T19：招聘方身份与岗位可信度 ====================

    /**
     * 招聘方身份覆盖率诊断：各身份的计数 + 行业字段的覆盖率。
     *
     * <p>存在的意义是<b>主动暴露标注不全</b>，而不是只报好消息。
     */
    EmployerStatsResponse employerStats();

    /** 单条岗位的可信度报告：等级 + 全部信号（每条带原文引用）。 */
    CredibilityReportResponse credibilityReport(Long jobId);

    /**
     * T96 任务1：一批岗位的可信度报告，一次拿全。
     *
     * <p><b>为什么要有它</b>：打开一次「智能匹配」是 20 条推荐，前端就要并发 20 个
     * {@code /api/job/{id}/credibility}。这不只是"请求多" —— 每个请求都要各自
     * 跑一遍跨表上下文（3 条 SQL）、各自查一次核验缓存，20 份重复开销叠在网关和
     * 数据库连接池上，而它们拿的是同一批上下文。
     *
     * <p><b>与单条的差别只有三处</b>（判级逻辑一行都不重写）：
     * <ol>
     *   <li>一次 SQL 取回全部岗位（{@code selectCredibilityInputs}，不含 raw_text）；</li>
     *   <li>跨岗位上下文与工商核验缓存各构建一次，全批共用；</li>
     *   <li>已落库的结论<b>直接读库</b>，只有库里没有的行才回退实时计算
     *       （并顺手回写，下次就不用算了）。</li>
     * </ol>
     *
     * <p><b>响应 key 是 jobId，不存在的 id 对应 {@code null} 而不是抛异常</b>：
     * 推荐结果里偶尔夹着已下线的岗位，为一条缺失让整批失败，前端就一屏都刷不出来。
     *
     * @param jobIds 想去重后的岗位 id（上限由 Controller 把关）
     * @return jobId → 报告；查不到的 id 值为 null。顺序与入参一致
     */
    Map<Long, CredibilityReportResponse> credibilityReportBatch(List<Long> jobIds);

    /** 全库可信度分布 + 每个信号的命中条数。 */
    CredibilityStatsResponse credibilityStats();

    /**
     * T92：一次性回填 —— 把 {@code credibility_signals} 为空的存量岗位算一遍并落库。
     *
     * <p><b>幂等可重跑</b>：只挑 signals 为 NULL 的行，跑第二次应当返回 0。
     *
     * @param limit 本次最多处理条数，≤0 表示按内部上限跑一批
     * @return 本次实际写入的条数
     */
    int backfillCredibility(int limit);

    /** 还剩多少条没算（回填端点的回执用，也便于验收看进度）。 */
    long pendingCredibilityBackfill();

    /**
     * T23/P0：全库数据新鲜度分布（各档计数 + 按来源分组 + 最早/最晚<b>采集</b>时间）。
     *
     * <p>T43 口径纠正：新旧一律按<b>采集时间</b> {@code created_at} 算 ——
     * {@code updated_at} 是"行最后被写入的时间"，会被回填、上下线切换这类非数据写入污染。
     *
     * <p>口径与 {@code SELECT COUNT(*), MAX(created_at), MIN(created_at) FROM job WHERE status=1}
     * 严格对齐，可以直接拿 SQL 结果和这个接口的返回值互相验证。
     */
    FreshnessStatsResponse freshnessStats();

    /**
     * T23/P1：列出需要重新采集的岗位。
     *
     * @param reason missing_industry / missing_scale / stale
     * @param limit  最多返回多少条
     */
    List<Map<String, Object>> refreshCandidates(String reason, int limit);

    /**
     * T23/P1：生成刷新计划。
     *
     * <p><b>注意它不采集任何东西。</b>返回的只是"该刷哪些、用什么关键词去搜"的清单，
     * 真正的采集必须走既有链路（drip-collect.ps1 → admin-service → 采集端），
     * 并受窗口时刻表与日上限约束。把"生成计划"和"执行采集"分开，
     * 是为了让风控约束不可能被一个接口调用绕过。
     *
     * @param reason missing_industry / missing_scale / stale
     * @param jobIds 指定岗位；为空时按 limit 从头取
     * @param limit  单次上限，超过 20 直接报错
     */
    List<Map<String, Object>> buildRefreshPlan(String reason, List<Long> jobIds, Integer limit);

    /**
     * T23/P1：岗位状态同步所需的信息。
     *
     * <p><b>它不执行真实同步。</b>要知道平台岗位是否已下线必须重新抓取，
     * 而本轮铁律禁止发起真实采集。所以这里只返回"要同步它需要什么"。
     */
    Map<String, Object> statusSyncInfo(Long jobId);

    // ==================== T29：工商主体核验 ====================

    /**
     * 核验某个岗位所属公司的工商主体。<b>会消耗天眼AI 额度</b>，
     * 只应由用户主动触发（岗位详情页 / 管理端单行按钮）。
     *
     * @param force true = 忽略缓存重查（会再花 2 次额度）
     * @return 核验结论，永不抛异常；无凭证/超时/匿名名时状态为 UNKNOWN
     */
    CompanyVerification verifyCompany(Long jobId, boolean force);

    /**
     * 批量核验（上限 10 家，超限抛 IllegalArgumentException → 400）。
     *
     * <p><b>刻意不提供"核验全部"。</b>全量核验既违背用户"只在需要时调用"的口径，
     * 也会瞬间烧掉大量额度。
     */
    CompanyVerifyBatchResponse verifyCompanies(CompanyVerifyRequest request);

    /** 额度说明文案（前端展示，避免用户不知情地消耗额度）。 */
    CompanyVerifyQuotaResponse verifyQuotaNote();

    /**
     * T96 任务2：管理端「数据质量」概览。
     *
     * <p>按来源给出「有多少岗位 / 其中多少有 JD / 多少有技能标签」，
     * 外加可信度等级分布与新鲜度三桶。
     * <b>口径全部写在 {@link com.smartrecruit.job.dto.DataQualityResponse} 的类注释里</b>。
     *
     * <p>结果缓存 60 秒（Redis）。这是全库聚合，入库时会失效；
     * 60 秒的窗口是为了让"多人同时打开管理端"不至于每人打一次全表扫描。
     */
    DataQualityResponse dataQuality();
}
