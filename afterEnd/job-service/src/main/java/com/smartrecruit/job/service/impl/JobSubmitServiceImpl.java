package com.smartrecruit.job.service.impl;

import com.smartrecruit.common.enums.NotificationType;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.job.dto.JobSubmitRequest;
import com.smartrecruit.job.dto.JobSubmitResponse;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.exception.SubmitRateLimitedException;
import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.credibility.CredibilityPersistenceService;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.NotificationMapper;
import com.smartrecruit.job.salary.SalaryParser;
import com.smartrecruit.job.service.JobSubmitService;
import com.smartrecruit.job.util.PlainTextSanitizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 用户投稿岗位的实现（T78 ④）。
 *
 * <p><b>它做了什么</b>：校验 → 净化 → 频控 → 落库（{@code source=user_submit} /
 * {@code status=0}）→ 给投稿人写一条"已受理"通知。最后那一步不是客套：
 * {@code job} 表没有投稿人列（工单 §D 禁止改表），审核通过时要通知谁，
 * 只能靠这条通知行的 {@code user_id} 反查（见 {@link NotificationType#JOB_SUBMIT_RECEIVED}）。
 * 所以本方法是 {@code @Transactional} 的：<b>岗位与"受理通知"要么都在、要么都不在</b> ——
 * 少了通知就等于这条投稿永远等不到结果告知。
 *
 * <p><b>为什么 {@code status=0} 能当"待审"用</b>：{@code job.status} 只有 1/0 两种含义
 * （{@code tinyint NOT NULL DEFAULT 1}，注释是"1=有效, 0=失效"）。
 * T78 把 {@code source='user_submit' AND status=0} 定义为"待审" —— 这是<b>语义借用</b>：
 * 同一个值同时表示"待审"和"已被管理员下架"。
 * 取舍写进报告：好处是 0 改表；代价是管理端必须<b>同时看 source 与 status</b> 才能区分
 * （采集岗位的 {@code status=0} 永远是"下架"，只有 {@code user_submit} 的 {@code status=0}
 * 才可能是"待审"）。审核通过后再被下架时它仍是 {@code status=0}，
 * 这两种情况在库里不可区分 —— 已在报告的"已知局限"里如实写明。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JobSubmitServiceImpl implements JobSubmitService {

    /** 投稿来源标识。管理端"待审队列"就是按它 + status=0 筛。 */
    public static final String SOURCE_USER_SUBMIT = "user_submit";

    /**
     * T103：{@code job.jd_source} 的取值之一 —— 用户投稿填写的 JD。
     * 另两个取值 {@code detail} / {@code raw_fallback} 由 {@code JobIngestServiceImpl} 写入。
     */
    private static final String JD_SOURCE_MANUAL = "manual";

    // ==================== 逐字段长度上限（与库列宽对齐，宁严不宽） ====================
    // 为什么在应用层卡：MySQL 8 默认严格模式，超长会抛 "Data too long for column"，
    // 而 GlobalExceptionHandler 对数据库异常只回一句"服务器内部错误"（刻意脱敏），
    // 用户只会看到"失败了"却不知道是哪个字段太长。在这里卡住就能给出具体提示。
    private static final int MAX_TITLE = 100;      // job.title varchar(100)
    private static final int MAX_COMPANY = 50;     // job.company_name varchar(50)
    private static final int MAX_CITY = 20;        // job.city varchar(20)
    private static final int MAX_SALARY = 30;      // job.salary_range varchar(30)
    private static final int MAX_DESCRIPTION = 4000; // job.description 是 text(64KB)，4000 是本功能自设的上限
    private static final int MAX_SOURCE_URL = 2048;  // job.source_url varchar(2048)

    /** 通知表的列宽（与 e3_notification.sql 对齐）。 */
    private static final int NOTIFY_TITLE_MAX = 120;
    private static final int NOTIFY_CONTENT_MAX = 500;

    /**
     * 链接形态：只认 {@code http/https}。
     *
     * <p>不放行 {@code javascript:} / {@code data:} —— 这类"看起来像链接"的值
     * 一旦被前端渲染成 {@code <a href>}，点一下就是 XSS/钓鱼。
     * 这里<b>只做形态判定</b>，不做真实可达性检查（那要出网，且投稿链接多为需登录的招聘页）。
     */
    private static final Pattern URL_PATTERN = Pattern.compile("^https?://\\S+$", Pattern.CASE_INSENSITIVE);

    // ==================== ④-6 最小频控（不引依赖） ====================
    /**
     * 频控窗口与额度：同一用户 <b>10 分钟内最多 3 条</b>。
     *
     * <p>为什么必须有：本端点"登录即可、无审核前限制"，不设闸门就是一个
     * 单账号可无限灌库的入口。
     *
     * <p>为什么用内存计数而不是 Redis（项目里已有 redis 依赖）：本项目的 Redis
     * 到 T78 为止<b>没有任何一处业务在用</b>，为频控第一次引入运行时依赖会带来
     * "Redis 没起就投不了稿"的新故障面；而投稿是低频人工动作，单机内存足够。
     * 代价（已写入报告）：<b>计数不跨实例、重启归零</b>，
     * 属于"提高门槛"而不是"严格限流"，要真限流应上 Redis 计数或网关层限流。
     */
    private static final int RATE_WINDOW_MS = 10 * 60 * 1000;
    private static final int RATE_MAX_IN_WINDOW = 3;

    /** userId → 最近若干次"受理成功"的时间戳（毫秒）。 */
    private final Map<Long, Deque<Long>> recentSubmits = new ConcurrentHashMap<>();

    private final JobMapper jobMapper;
    /** 写"已受理"通知 + 供审核时反查投稿人，见类注释与 NotificationMapper 的说明。 */
    private final NotificationMapper notificationMapper;
    /** T92：投稿入库后算好可信度落库（与采集入库同一套口径）。 */
    private final CredibilityPersistenceService credibilityPersistence;
    /** T92：投稿入库后失效缓存并 bump 推荐池版本号。 */
    private final JobCacheService jobCache;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public JobSubmitResponse submit(JobSubmitRequest request, Long submitterId) {
        if (submitterId == null) {
            // 正常路径上 Controller 已经拦掉了；这里再兜一次，保证"没有身份就一定不入库"。
            throw new IllegalArgumentException(ResultCode.UNAUTHORIZED.getMessage());
        }
        if (request == null) {
            throw new IllegalArgumentException("投稿内容为空");
        }

        String title = requireText(request.getTitle(), "岗位名称", MAX_TITLE);
        String companyName = requireText(request.getCompanyName(), "公司名称", MAX_COMPANY);
        String city = requireText(request.getCity(), "城市", MAX_CITY);
        String description = requireText(request.getDescription(), "职位描述", MAX_DESCRIPTION);
        String sourceUrl = requireUrl(request.getSourceUrl());
        String salaryRange = optionalText(request.getSalaryRange(), "薪资范围", MAX_SALARY);

        // 频控放在全部校验之后：写错一个字段不该消耗用户当天的投稿额度。
        checkRateLimit(submitterId);

        // 入库前净化（R4-2 双保险的第一层）。净化后再落库 ——
        // 注意净化只删标签、不改字符数上限以外的内容，长度校验已在上面按**用户原文**做过。
        String safeDescription = PlainTextSanitizer.sanitize(description);

        Job job = new Job();
        job.setSource(SOURCE_USER_SUBMIT);
        job.setSourceUrl(sourceUrl);
        job.setTitle(title);
        job.setCompanyName(companyName);
        job.setCity(city);
        job.setSalaryRange(salaryRange);
        // T149：投稿也是入库，三列必须一视同仁地算好 —— 否则新投稿的岗位
        // 在"按薪资筛"里永远查不到（salary_min_k 一直是 NULL），而列表上又显示着薪资原文，
        // 用户看到的是"明明写了 15-30K 却筛不出来"，属于最难解释的一类 bug。
        // 投稿薪资是用户手填的，格式比采集端更不可控，解析失败就留 NULL（不猜）。
        applySalaryStruct(job, salaryRange);
        job.setDescription(safeDescription);
        // T103：投稿表单里用户填的那一栏，本身**就是 JD 正文**，所以同时写 jd_text。
        //
        // 为什么 description 也保留这段正文（而不是留空）：
        //   1) T19 的 JobDescriptionParser 现在解析的就是它 —— 留空会让投稿岗位的
        //      身份/等级解析输入从"一段纯文本"变成 null，虽然没有可辨识字段时两者结果
        //      都是空，但那是"碰巧一样"，不该靠碰巧；
        //   2) 可回滚：T103 之前这条岗位长什么样，回滚后还是什么样。
        // 投稿是唯一一处 description 与 jd_text 内容相同的路径，因为它没有采集字段可拼标签串。
        job.setJdText(safeDescription);
        job.setJdSource(JD_SOURCE_MANUAL);
        // 经验/学历/行业/规模/福利一律**留空**：投稿表单里没有这些字段，
        // 编造默认值会让可信度分级与筛选维度出现假数据（项目一贯口径：宁缺不编）。
        job.setStatus(0);
        // published_at 用"投稿时刻"：列表按它倒序，留空会让这条岗位的排序位置无从解释。
        job.setPublishedAt(LocalDateTime.now());
        // raw_text 保持 NULL —— 它是"采集原始输出"的列，投稿没有原始输出；
        // 更要紧的是它会被 SELECT * 带进 /api/job/list 的响应体，不该放任何投稿人信息。

        jobMapper.insert(job);
        Long jobId = job.getId();

        // T92：投稿也是入库，同样把可信度算好落库，审核通过后不用等回填。
        // 放这里而不是更早 —— insert 之后才有 id，评估器要按 id 数技能标签。
        // 投稿走单条版本：一次投稿就一条，没有批量上下文可复用。
        credibilityPersistence.computeAndPersist(job);
        // 虽然新投稿是 status=0（不在在招池里），但它是"库里多了一条岗位"这个事实，
        // 管理端统计口径会变；审核通过时 updateStatus 还会再 bump 一次。
        jobCache.evictOnJobChange();
        jobCache.bumpPoolVersion();

        writeReceivedNotification(submitterId, jobId, title, companyName, city);

        log.info("受理用户投稿：submitterId={}, jobId={}, title={}", submitterId, jobId, title);

        JobSubmitResponse response = new JobSubmitResponse();
        response.setJobId(jobId);
        response.setStatus(0);
        response.setSource(SOURCE_USER_SUBMIT);
        response.setNotice("投稿已受理，管理员审核通过后会在这里（站内通知）告知结果。");
        return response;
    }

    // ==================== 频控 ====================

    /**
     * 检查并记录一次投稿。
     *
     * <p>检查与记录在同一把锁里完成，避免"两个并发请求同时通过检查"。
     * 计的是<b>发起次数</b>而不是成功次数：受理之后才失败（例如库写不进去）也照样扣一次，
     * 这是刻意选的"宁可严一点"——反过来（失败不计数）会让攻击者用必然失败的请求无限试探。
     */
    private void checkRateLimit(Long userId) {
        Deque<Long> stamps = recentSubmits.computeIfAbsent(userId, k -> new ArrayDeque<>());
        long now = System.currentTimeMillis();
        synchronized (stamps) {
            while (!stamps.isEmpty() && now - stamps.peekFirst() > RATE_WINDOW_MS) {
                stamps.pollFirst();
            }
            if (stamps.size() >= RATE_MAX_IN_WINDOW) {
                long waitMs = RATE_WINDOW_MS - (now - stamps.peekFirst());
                long waitMin = Math.max(1, (waitMs + 59_999) / 60_000);
                throw new SubmitRateLimitedException("投稿过于频繁：每 " + (RATE_WINDOW_MS / 60_000)
                        + " 分钟最多 " + RATE_MAX_IN_WINDOW + " 条，请 " + waitMin + " 分钟后再试");
            }
            stamps.addLast(now);
        }
        // 顺手清理"整条都过期"的条目，避免长期运行后 map 里堆着不再投稿的用户。
        recentSubmits.entrySet().removeIf(e -> {
            Deque<Long> d = e.getValue();
            synchronized (d) {
                return d.isEmpty() || now - d.peekLast() > RATE_WINDOW_MS;
            }
        });
    }

    // ==================== 通知 ====================

    /**
     * 给投稿人写"已受理"通知。
     *
     * <p>它同时是"投稿人 ↔ jobId"的关联存储（类注释），所以插不进去时<b>必须让整个投稿失败</b>：
     * 静默吞掉会得到一条"永远等不到审核结果的投稿"，那是比报错更难发现的问题。
     */
    private void writeReceivedNotification(Long submitterId, Long jobId, String title, String company, String city) {
        NotificationType type = NotificationType.JOB_SUBMIT_RECEIVED;
        String notifyTitle = truncate("岗位投稿已提交：" + title, NOTIFY_TITLE_MAX);
        String content = truncate(
                "你投稿的《" + title + "》（" + company + " · " + city + "）已受理，正在等待管理员审核。"
                        + "审核通过后它会出现在职位列表里，结果会在这里再通知你一次。",
                NOTIFY_CONTENT_MAX);
        int created = notificationMapper.insertIfAbsent(
                submitterId, type.getCode(), notifyTitle, content, type.getBizType(), jobId);
        log.info("投稿受理通知：submitterId={}, jobId={}, created={}", submitterId, jobId, created);
    }

    // ==================== 校验与文本工具 ====================

    /**
     * T149：薪资原文 → 三列（{@code salary_min_k / salary_max_k / salary_interval}）。
     *
     * <p>与采集入库用的是同一个 {@link SalaryParser}（同一个真相，不是两套规则），
     * 但**计数**放在这里没有意义：一次投稿只有一条，日志里那条 "受理用户投稿"
     * 已经带了 jobId，出问题按 id 查就行。所以这里只 debug 打解析失败，
     * 不引入第二个累计计数器。
     */
    private void applySalaryStruct(Job job, String rawSalary) {
        SalaryParser.Result result = SalaryParser.analyze(rawSalary);
        if (result.status() == SalaryParser.Status.PARSED) {
            SalaryParser.Salary salary = result.value();
            job.setSalaryMinK(salary.minK());
            job.setSalaryMaxK(salary.maxK());
            job.setSalaryInterval(salary.interval().code());
        } else if (result.status() == SalaryParser.Status.FAILED) {
            // 面议 / 空串走不到这里：那是 NEGOTIABLE，三列留 NULL 本来就是正确结果。
            log.debug("[SALARY] 投稿薪资解析失败，三列写 NULL：raw={}", rawSalary);
        }
    }

    /** 必填文本：非空、去首尾空白、不超长（超长直接报错并说明是哪个字段）。 */
    private static String requireText(String value, String field, int max) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + "不能为空");
        }
        String text = value.trim();
        if (text.length() > max) {
            throw new IllegalArgumentException(field + "最多 " + max + " 个字，当前 " + text.length() + " 个");
        }
        return text;
    }

    /** 选填文本：空 → null；有值则校验长度。 */
    private static String optionalText(String value, String field, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return requireText(value, field, max);
    }

    /** 必填且必须像链接（http/https）。 */
    private static String requireUrl(String value) {
        String url = requireText(value, "岗位原始链接", MAX_SOURCE_URL);
        if (!URL_PATTERN.matcher(url).matches()) {
            throw new IllegalArgumentException("岗位原始链接必须以 http:// 或 https:// 开头，且不能含空格");
        }
        return url;
    }

    /**
     * 按列宽截断（仅用于**系统生成的通知文案**）。
     *
     * <p>与用户输入的处理刻意不同：用户输入超长是 400 报错（不静默截断，工单 §B-1 要求），
     * 而通知正文是我们自己拼的，超长只会让 INSERT 抛错、把用户已经成功的投稿连带回滚，
     * 那是本末倒置 —— 所以这里截断并留一个省略号。
     */
    private static String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max - 1) + "…";
    }
}
