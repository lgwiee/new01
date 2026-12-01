package com.smartrecruit.job.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.job.client.BossApiClient;
import com.smartrecruit.job.client.CollectorDetailException;
import com.smartrecruit.job.cache.JobCacheService;
import com.smartrecruit.job.budget.CrawlBudgetService;
import com.smartrecruit.job.budget.dto.ReserveRequest;
import com.smartrecruit.job.budget.dto.ReserveResponse;
import com.smartrecruit.common.security.TokenAuth;
import com.smartrecruit.job.credibility.CredibilityPersistenceService;
import com.smartrecruit.job.dto.BossJobItem;
import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.dto.IngestResponse;
import com.smartrecruit.job.dto.JdBackfillRequest;
import com.smartrecruit.job.dto.JdBackfillResponse;
import com.smartrecruit.job.dto.JdBackfillSubmitResponse;
import com.smartrecruit.job.dto.JdBackfillTarget;
import com.smartrecruit.job.dto.JdBackfillTaskStatus;
import com.smartrecruit.job.ingest.IngestGuard;
import com.smartrecruit.job.ingest.IngestGuardResult;
import com.smartrecruit.job.platform.DetailCapability;
import com.smartrecruit.job.platform.DetailCommand;
import com.smartrecruit.job.platform.PlatformFailures;
import com.smartrecruit.job.platform.PlatformJobItem;
import com.smartrecruit.job.platform.Platforms;
import com.smartrecruit.job.platform.PlatformScraper;
import com.smartrecruit.job.platform.PlatformScraperRegistry;
import com.smartrecruit.job.platform.SearchCommand;
import com.smartrecruit.job.platform.SearchResult;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.entity.JobSkill;
import com.smartrecruit.job.entity.SkillTag;
import com.smartrecruit.job.entity.SpiderLog;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import com.smartrecruit.job.mapper.SkillTagMapper;
import com.smartrecruit.job.mapper.SpiderLogMapper;
import com.smartrecruit.job.salary.SalaryParser;
import com.smartrecruit.job.service.JobIngestService;
import com.smartrecruit.job.util.CityCatalog;
import com.smartrecruit.job.util.RefreshKeywordExtractor;
import com.smartrecruit.job.util.SourceJobIdExtractor;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.DigestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 采集入库实现。
 *
 * <h3>去重策略（T116 起：平台岗位 ID 优先，URL hash 兜底）</h3>
 * <ol>
 *   <li><b>第一优先级</b>：{@code source_job_id} 抽得出来 → 查
 *       {@code (source, source_job_id)} 是否已存在。命中就补 JD（T112 规则）、
 *       刷 last_seen_at，<b>不插新行</b>。这样同一个岗位带 {@code ?ka=search_list_1}、
 *       翻页参数、{@code http}/{@code https} 不同的 URL 再来，不会被当成新岗位；</li>
 *   <li><b>兜底</b>：抽不出 ID（未适配的源 / URL 形态变了）→ 退回
 *       {@code spider_log} 的 url hash 判重（T116 之前的老逻辑，行为不变）。
 *       这一路命中时若本次能抽出 ID，会<b>顺手把 ID 补进那一行</b>（自愈），
 *       下次它就走第一优先级了。</li>
 * </ol>
 *
 * <p>为什么不能只留第一优先级：{@code source_job_id} 允许为 NULL，
 * 而 NULL 行的判重只能靠 URL —— 去掉兜底等于让这些行每次采集都插一条新的。
 *
 * <p><b>部署顺序有硬要求</b>：{@code 2026-10-26 之后必须先执行
 * afterEnd/sql/t116_job_source_id.sql 再重启本服务}。列不存在时
 * {@link JobMapper#selectIdBySourceJobId} 会直接抛 SQL 异常，
 * 每条记录都落进 {@code failed}（入库全红）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JobIngestServiceImpl implements JobIngestService {

    /**
     * 「有 JD」的字符数下界（T100 / T103）。
     *
     * <p><b>必须与 {@code JobServiceImpl#JD_MIN_LENGTH}（数据质量卡片的口径）同值</b>：
     * 这里是"JD 正文够不够长、值不值得当正文存"，那里是"面板上算不算有 JD"。
     * 两处不同值会造出"入库认为有、面板认为没有"的数据 —— 而且不报错，只是数字对不上。
     * 改动时两处一起改。
     */
    private static final int JD_MIN_LENGTH = 80;

    /**
     * {@code job.security_id} 的列宽上限（T163）。
     *
     * <p>实测 270 条真实 item：min 224 / 中位 328 / max 332 —— <b>工单原写的 255
     * 只装得下 9.6%</b>，所以列定 varchar(512)，这个常量必须与 DDL 字节级对齐
     * （改一处不改另一处，超长的值会落进"截断"分支或直接 1406）。
     *
     * <p>它只用于"超长就写 NULL"这个判断，<b>不用于截断</b>。
     */
    private static final int SECURITY_ID_MAX_LENGTH = 512;

    /**
     * JD 正文的截断上限（按字符）。
     *
     * <p>jd_text 是 MEDIUMTEXT（16MB），装得下任何真实的 JD；16000 只是防御性上限，
     * 与 T100 给 description 定的上限同值，避免某天采集端返回一整篇网页时
     * 把详情接口的响应体撑到几 MB。<b>实测最长 JD 4551 字符，现有数据一条都不会被截断。</b>
     */
    private static final int MAX_JD_TEXT_CHARS = 16000;

    /**
     * 标签串的字段前缀。JD 正文**不会**以这些开头，标签串**一定**是其中之一。
     *
     * <p>用它来区分"这段文字是标签串还是正文"：只挡 {@code 行业：} 是不够的 ——
     * {@link #buildDescription} 在行业为空时从 {@code 规模：} 起头（如
     * {@code 规模：50-99人；招聘者：詹女士}），那样就会被当成 JD 存进 jd_text。
     */
    private static final String[] TAG_PREFIXES = {"行业：", "规模：", "融资阶段：", "招聘者：", "职位："};

    /** JD 正文的标志词。命中任意一个基本就能确认"这是岗位职责/任职要求"。 */
    private static final String[] JD_KEYWORDS = {"岗位职责", "任职要求", "工作职责", "职位描述"};

    /**
     * T165：入库时追加正文用的分隔标记（与 {@link #mergeRawText} 写出去的<b>同一个字符串</b>）。
     *
     * <p>注意 {@link #mergeRawText} 里的字面量是 {@code "\n\n--- 职位描述正文（平台返回）---\n"}，
     * 这里只取标记本体（不含前后换行）—— 提取时要能在任意上下文里定位它，
     * 而换行属于排版、不属于语义。两边必须一起改，所以常量就放在这里，
     * mergeRawText 也引用它，避免"写了一处、忘了另一处"。
     */
    private static final String PLATFORM_DESC_MARKER = "--- 职位描述正文（平台返回）---";

    /**
     * T165：智联检索响应里正文的真实键路径（<b>实测出来的，不是猜的</b>）。
     *
     * <p>2026-11-03 在库里那 3 条合法 JSON 的智联行上逐层 {@code JSON_KEYS()} 打过一遍：
     * <pre>
     *   JSON_KEYS(raw_text)                                  -> 122 个键，含 jobDetailData
     *   JSON_KEYS($.jobDetailData)                           -> 20 个键，含 position
     *   JSON_KEYS($.jobDetailData.position)                  -> 9 个键，含 desc
     *   JSON_KEYS($.jobDetailData.position.desc)             -> 8 个键，含 description
     *   JSON_TYPE($.jobDetailData.position.desc.description) -> STRING
     * </pre>
     * 与 {@code ZhilianPlatformScraper} 类注释里写的路径一致。
     */
    private static final String[] ZHILIAN_DESC_PATH =
            {"jobDetailData", "position", "desc", "description"};


    /**
     * 从"非标准 JSON 文本"里抠 {@code "jd": "..."} 的兜底正则。
     *
     * <p>分组 1 是字段值原文（保留 {@code \"}、{@code \n} 这类 JSON 转义），
     * 取出后还要反转义一次。
     */
    private static final Pattern JD_FIELD_PATTERN =
            Pattern.compile("\"jd\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    // ==================== T166：JD 正文 HTML → 纯文本 ====================
    //
    // 背景（实测，2026-11-03）：全站有 JD 903 条，其中 144 条的 jd_text 里带真标签
    // （含 "<div>" 的 127 条：raw_fallback 112 + detail 15），前端是 {{ job.jdText }}
    // 插值 + pre-wrap，所以用户看到的是字面 "<div> 岗位职责:</div>"。
    //
    // 清洗只做一次、只在一个地方做（入库/回填共用的 prepareJdText），前后端不各洗一遍 ——
    // 两边各洗一版，迟早出现"后端洗过的再被前端洗一次"的二义性（&amp;amp; 这类）。

    /**
     * T166：**块级**标签（含开关标签，分组 1 是斜杠）。
     *
     * <p>为什么不止 {@code br/p/div}：实测那 144 行里 17 行是 {@code <ol><li>…</li></ol>}
     * （智联详情整段是富文本列表）。{@code <li>} 只剥不留的话，
     * "…负责质检。负责记录数据。参与评审…" 会粘成一坨 —— 标签是删干净了，
     * 但用户要读的**条目边界**没了，那是比标签更糟的正文损失。
     */
    private static final Pattern JD_BLOCK_TAG_PATTERN = Pattern.compile(
            "(?i)<(/?)(br|p|div|li|ul|ol|dl|dt|dd|tr|td|th|table|thead|tbody|h[1-6]"
                    + "|section|article|header|footer|blockquote|pre|figure|hr)(?:\\s[^<>]*)?/?>");

    /** T166：段落级标签 —— 关闭时留一个空行，正文读起来才分段（{@code <p>}、标题、引用）。 */
    private static final Set<String> JD_PARAGRAPH_TAGS =
            Set.of("p", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "figure");

    /** T166：只留一个换行的标签 —— 开标签断行、闭标签不再断（相邻条目之间不会多出空行）。 */
    private static final Set<String> JD_LINE_TAGS = Set.of("li", "tr", "dt", "dd");

    /**
     * T166：块级边界的两个内部标记（换行先不直接写成 {@code \n}）。
     *
     * <p>为什么要用标记中转：{@code <div>a</div><div>b</div>} 如果每个标签都写 {@code \n}，
     * 会得到 {@code a\n\nb}（凭空多一个空行）；而如果只在一侧写，又会把
     * {@code 扫地机器人一类<div>试用期…} 里标签前那半句并进下一段的行首 ——
     * 实测真实样本两种形态都有。用"行级/段落级"两种标记先记下边界，
     * 再把**相邻的标记串**折叠成一个（{@link #JD_TAG_BREAK_RUN_PATTERN}），
     * 就能做到"标签只断一次、段落还能空一行"。
     *
     * <p>正文本身里的真实换行不参与这套折叠 —— 它们是人写进去的段落，不是标签噪声。
     */
    private static final char JD_LINE_BREAK = '\u0002';
    private static final char JD_PARA_BREAK = '\u0001';

    /**
     * T166：相邻块级标记串（中间只夹空白）→ 合成一个边界。
     *
     * <p>命中的那一段如果含段落级标记，就升级成空行；否则就是一个换行。
     */
    private static final Pattern JD_TAG_BREAK_RUN_PATTERN = Pattern.compile(
            "(?:[\u0001\u0002][ \\t\\r\\n]*){2,}");

    /**
     * T166：剩余标签（行内标签 + 任何带属性的标签）整体剥掉。
     *
     * <p>必须以字母开头才算标签 —— {@code 1<2} / {@code 年龄<35} 这种正文里的
     * 半角尖括号不能被当成标签吃掉（实测 JD 里确实有"小于"写成 {@code <} 的行情）。
     * 单字母标签只认小写（{@code <b>/<i>/<p>}）：{@code 熟悉模板 <T>} 里的 {@code <T>}
     * 是泛型写法，不是标签，吃掉它就是在删正文。
     */
    private static final Pattern JD_ANY_TAG_PATTERN = Pattern.compile(
            "</?(?:[a-zA-Z][a-zA-Z0-9:._-]+|[a-z])(?:\\s[^<>]*)?/?>");

    /** T166：HTML 注释整段删（注释里的文字不是正文）。 */
    private static final Pattern JD_HTML_COMMENT_PATTERN =
            Pattern.compile("(?s)<!--.*?-->");

    /**
     * T166：常见实体反转义。
     *
     * <p><b>单轮只解一层</b>（不在正则里递归）：递归解会把 {@code &amp;lt;} 直接解成 {@code <}，
     * 中途没有任何"停下来"的机会。真正决定解几层的是外层
     * {@link #htmlToPlainText} 的固定点循环 —— 它跑的是"解一层 → 看是否还有可解的"，
     * 所以最多三层，且结果一定稳定（{@code f(f(x)) == f(x)}）。
     */
    private static final Pattern JD_ENTITY_PATTERN = Pattern.compile(
            "&(nbsp|amp|lt|gt|quot|apos|emsp|ensp|thinsp|ldquo|rdquo|lsquo|rsquo"
                    + "|mdash|ndash|hellip|middot|bull|copy|reg|#\\d+|#[xX][0-9a-fA-F]+);");

    private static final Map<String, String> JD_NAMED_ENTITIES = Map.ofEntries(
            Map.entry("nbsp", " "), Map.entry("amp", "&"), Map.entry("lt", "<"),
            Map.entry("gt", ">"), Map.entry("quot", "\""), Map.entry("apos", "'"),
            Map.entry("emsp", "\u2003"), Map.entry("ensp", "\u2002"),
            Map.entry("thinsp", "\u2009"), Map.entry("ldquo", "\u201c"),
            Map.entry("rdquo", "\u201d"), Map.entry("lsquo", "\u2018"),
            Map.entry("rsquo", "\u2019"), Map.entry("mdash", "\u2014"),
            Map.entry("ndash", "\u2013"), Map.entry("hellip", "\u2026"),
            Map.entry("middot", "\u00b7"), Map.entry("bull", "\u2022"),
            Map.entry("copy", "\u00a9"), Map.entry("reg", "\u00ae"));

    /** T166：连续空行折叠上限 —— 最多保留 1 个空行（即最多 2 个连续换行）。 */
    private static final Pattern JD_BLANK_LINES_PATTERN = Pattern.compile("\\n{3,}");

    /** T166：行内空白（空格/制表/&nbsp;解出来的全角空格）折叠成单个空格。 */
    private static final Pattern JD_INLINE_SPACE_PATTERN = Pattern.compile("[ \\t\\u00a0\\u3000]{2,}");

    private final BossApiClient bossApiClient;
    private final JobMapper jobMapper;
    private final JobSkillMapper jobSkillMapper;
    private final SkillTagMapper skillTagMapper;
    private final SpiderLogMapper spiderLogMapper;
    private final ObjectMapper objectMapper;
    /** T92：入库后算好可信度落库。 */
    private final CredibilityPersistenceService credibilityPersistence;
    /** T92：入库后失效筛选项/统计缓存，并 bump 推荐池版本号。 */
    private final JobCacheService jobCache;

    /** T148-P1②：bridge 回传结果当不可信输入校验（入库前逐字段定界 + 清洗）。 */
    private final IngestGuard ingestGuard;

    /**
     * T151：平台注册表。<b>本服务里"去哪个平台、怎么去"的唯一入口。</b>
     *
     * <p>改造前这里没有这一层：{@code ingest} 直接调 {@code bossApiClient}，
     * 而"这个平台有没有详情、等多久、引用键是什么"要靠下面几处 if/else 分散判断。
     * 现在按 {@code request.getPlatform()} 从注册表取一个 {@code PlatformScraper}，
     * 加平台不需要再回本文件改任何一行。
     *
     * <p>构造注入（不是字段注入）：缺了它服务根本不该起得来 ——
     * 那种"能起但采集全废"的状态最难查（详见 {@code PlatformScraperRegistry} 类注释）。
     */
    private final PlatformScraperRegistry scraperRegistry;

    // ==================== T149：薪资结构化计数 ====================

    /**
     * 薪资解析成功 / 失败的累计计数（进程内，不落库）。
     *
     * <p>为什么要有：工单要求"解析失败 → 三列 null + 计数打点"。
     * 失败必须是<b>可见的</b>——三列写 NULL 和"面议"长得一模一样，
     * 没有计数就没人能回答"到底有多少条是解析不出来、还是本来就没数字"。
     *
     * <p>只记累计值而不单独建表：这是运维观察项，不是业务指标；
     * 日志里能看到"入 N 条、解析失败 M 条"就够定位问题了（失败的原文在 DEBUG 里）。
     */
    private final AtomicLong salaryParsedTotal = new AtomicLong();
    private final AtomicLong salaryFailedTotal = new AtomicLong();

    @Override
    @Transactional(rollbackFor = Exception.class)
    public IngestResponse ingest(IngestRequest request) {
        List<BossJobItem> items;
        // T158：搜索这一轮"详情是怎么补的"（采集端 self-report）。导入模式没有搜索，恒为 null。
        SearchResult searchMeta = null;

        if (request.getRawText() != null && !request.getRawText().isBlank()) {
            // 导入模式：管理端大盘里手工粘贴的爬取结果，不发起网络采集
            items = parseRawText(request.getRawText());
            log.info("导入模式：从粘贴文本解析出 {} 条记录", items.size());
        } else {
            if (request.getQuery() == null || request.getQuery().isBlank()) {
                throw new IllegalArgumentException("搜索关键词不能为空");
            }
            // T148-P1①：改"一次性 pages=N 拿整批"为"逐页驱动采集端 + 不足一页即终止"，
            // 让 job-service 这一层也能在平台 lie 出 has_more 时少发请求（详见 T148 报告 §定位）。
            //
            // T151：这一行从 {@code bossApiClient.searchWithPageGuard(request)} 换成了
            // "按平台取适配器" —— 守卫逻辑本身（以及它发出的每一个请求）一个字都没改，
            // 唯一的区别是"由谁去调、以哪个平台的名义调"。等价性见
            // {@code PlatformScraperEquivalenceT151Test}。
            SearchResult result = searchViaScraper(request);
            searchMeta = result;
            items = result.getItems().stream().map(PlatformJobItem::toBossJobItem).toList();
            log.info("采集端返回 {} 条，开始入库", items.size());
        }

        // T148-P1②：bridge 回传结果当不可信输入校验（入库前）。
        // 清洗后的可入库列表替代入参继续走下面的入库循环；被拒的那几条不会被插入，
        // 也不影响本批其余条目（单条失败只计 failed、不回滚整批，是 T148 之前就有的行为）。
        IngestGuardResult guardResult = ingestGuard.filter(items);
        int pulled = guardResult.getReceived();
        if (guardResult.getRejected() > 0) {
            log.warn("[T148] bridge 回传校验：received={}, accepted={}, rejected={}, 原因分桶={}, 样本={}",
                    guardResult.getReceived(), guardResult.getAccepted(), guardResult.getRejected(),
                    guardResult.getRejectedByReason(), guardResult.getSamples());
        } else {
            log.info("[T148] bridge 回传校验：received={}, accepted={}, rejected=0（全部通过）",
                    guardResult.getReceived(), guardResult.getAccepted());
        }
        items = guardResult.getAcceptedItems();

        // T23/P3：本批数据的来源。取值优先级 显式 source > 采集端给的 source > platform > boss。
        // 关键是"智联的数据绝不能写成 boss" —— 所以 platform 参与兜底，
        // 而不再像以前那样无条件写死 "boss"。
        String resolvedSource = resolveSource(request);

        int inserted = 0;
        int duplicated = 0;
        int failed = 0;
        // T112/A：判重命中、但本次带了 JD 而库里那行没有 —— 只补 JD，不算新增。
        // 必须与 inserted 分开计数：这一种不产生新行、不写 spider_log，
        // 把它算进 inserted 会让"本轮新增 N 条"和 job 表行数对不上。
        int backfilled = 0;
        // T108：本次新增的岗位里真正带上了 JD 正文的条数。
        // 只算新增行：重复跳过的那批早就入过库，把它们算进来会让
        // "本轮写入 JD 的条数"看起来比实际抓到的多。
        // ⚠️ T112 之后口径不变：老岗位补来的 JD 记在 backfilled，不进这里。
        int withJdCount = 0;
        List<String> failures = new ArrayList<>();
        // T92：本次真正写进去的岗位，最后统一算可信度。
        // 为什么不在循环里逐条算 —— 见下面的 computeAndPersistAll 调用处。
        List<Job> insertedJobs = new ArrayList<>();
        // T102：本批"在列表里出现过"的 URL（新增的也算）。
        // 用来刷新 last_seen_at —— 它是每日下架扫描的唯一输入。
        List<String> seenUrls = new ArrayList<>();
        // T116：按平台 ID 判重命中的行 id。这些行的 source_url 可能与本批给的 URL 不同
        // （这正是判重键换掉的原因），所以按 URL 刷不到它们，必须按 id 单独刷一次。
        // 漏掉这一步的后果是静默的：在招岗位 7 天后被 not_in_list_7d 误判下架。
        List<Long> seenHitIds = new ArrayList<>();
        // 同一批共用一个时间戳：回填的 last_seen_at 要跟本批其它行完全一致，
        // 否则"同一轮采集"在库里会散成几十个不同时刻。
        LocalDateTime batchAt = LocalDateTime.now();

        for (BossJobItem item : items) {
            try {
                if (item.getSourceUrl() == null || item.getSourceUrl().isBlank()) {
                    failed++;
                    failures.add("缺少 source_url: " + item.getTitle());
                    continue;
                }
                String url = item.getSourceUrl().trim();
                seenUrls.add(url);

                // 同一条记录写库与判重必须用**同一个** source 字符串，否则会出现
                // "按 source='boss' 插入、按 source='BOSS' 查重"这种永远命中不了的组合。
                String itemSource = resolveItemSource(item, resolvedSource);
                String sourceJobId = SourceJobIdExtractor.extract(url);
                // T163：本次这条能不能提供一个 security_id（只有 boss 有）。
                // 判重命中时要用它补写老行 —— 存量 519 条 boss 岗位这一列全是 NULL，
                // 只写"新插入"的话，13% → 100% 的收益对它们一条都不成立。
                String securityId = securityIdOf(item, itemSource);

                // ---- 第一优先级：平台岗位 ID（T116）----
                Long hitId = (sourceJobId == null)
                        ? null
                        : jobMapper.selectIdBySourceJobId(itemSource, sourceJobId);
                // 必须连 id > 0 一起判：MyBatis 查不到会返回 null，但"返回 0 表示没查到"
                // 这种写法（IFNULL 包装、部分 ORM、以及单元测试里的 mock —— Mockito 对
                // Long 这类包装类型给的是 0L 而不是 null）在现实里都出现过。
                // 只判 null 的后果很重：0 会被当成命中的行 id，于是这条岗位既不插入、
                // 也不写 spider_log，而按 id=0 补 JD 又更新 0 行 —— 整条数据被静默吞掉。
                if (hitId != null && hitId > 0) {
                    // 命中：同一个岗位换了 URL 回来。按 T112 的规则补 JD（按 id 定位 ——
                    // 这里 URL 与库里那行可能不一致，按 url 定位会一行都更新不到）。
                    if (tryBackfillJdById(hitId, item)) {
                        backfilled++;
                    } else {
                        duplicated++;
                    }
                    // T163：顺手把 security_id 补进这一行（只在原值为空时写）。
                    // 放在补 JD 之后：补 JD 成功与否与它无关，两者都是"幂等补写"。
                    fillSecurityIdById(hitId, securityId);
                    seenHitIds.add(hitId);
                    continue;
                }

                // ---- 兜底：URL hash（老数据 / 抽不出 ID 的源）----
                String urlHash = DigestUtils.md5DigestAsHex(url.getBytes(StandardCharsets.UTF_8));
                if (spiderLogMapper.countByUrlHash(urlHash) > 0) {
                    // 能抽出 ID 却没按 ID 命中，说明库里这行还是老数据（列是 NULL）。
                    // 顺手补上，让它下次走第一优先级 —— 这段自愈逻辑跑完之后，
                    // "URL 换了但 ID 没变"的重复行就不会再产生。
                    if (sourceJobId != null) {
                        try {
                            jobMapper.updateSourceJobIdBySourceUrl(url, sourceJobId);
                        } catch (Exception e) {
                            // 自愈失败不影响本条判定（判重结论已经成立），只丢一条日志。
                            log.warn("[T116] 回填 source_job_id 失败（不影响判重）：{} -> {}",
                                    url, e.getMessage());
                        }
                    }
                    // T112/A：命中判重不再一律 continue —— 老岗位重采时补 JD，是日常路径上
                    // 唯一能提高 JD 覆盖率的入口（只修 B 的一次性批量治不了根）。
                    // 前提很硬：本次带 JD（≥80 字符）且库里那行没有；否则维持原语义。
                    if (tryBackfillJd(item, batchAt)) {
                        backfilled++;
                    } else {
                        duplicated++;
                    }
                    // T163：与上面按 id 命中的分支同理 —— 这一路也能顺手把 security_id 补上。
                    // 定位用 URL：这一路本来就只知道 URL（ID 是能抽出来才走了上面那一支）。
                    fillSecurityIdBySourceUrl(url, securityId);
                    continue;
                }

                Job job = convertToJob(item, resolvedSource);
                jobMapper.insert(job);

                saveSkills(job.getId(), item.getSkills());

                spiderLogMapper.insert(new SpiderLog(urlHash, item.getSourceUrl(), 1));
                insertedJobs.add(job);
                inserted++;
                // T108：jd_text 是否有值是"带 JD 采集"唯一的成效指标。
                // 判断放在这里而不是 convertToJob 里返回个标志位：这一层才知道
                // 这条是不是"新增"，而统计口径要的是新增。
                if (job.getJdText() != null && !job.getJdText().isBlank()) {
                    withJdCount++;
                }

            } catch (Exception e) {
                failed++;
                failures.add(item.getTitle() + " -> " + e.getMessage());
                log.error("职位入库失败: {}", item.getTitle(), e);
            }
        }

        // T102：本批出现过的岗位都算"看到了" —— 刷新 last_seen_at 并清 miss_count。
        // 放在这里而不是循环里逐条 UPDATE：一批 40~100 条，逐条更新就是 40~100 次往返。
        //
        // 只更新 status=1 的行，且**不动 status**：列表里又出现不等于应该自动恢复上线
        // （T102 任务2-4：不自动恢复，避免"今天恢复明天又下架"的抖动）。
        //
        // 失败只 WARN 不回滚：岗位数据已经写进去了，而 last_seen_at 只是下架判定的输入，
        // 下一次采集会再刷一遍。为一个"辅助字段"把整批入库回滚，代价明显不对等。
        if (!seenUrls.isEmpty()) {
            try {
                int touched = jobMapper.touchSeenBySourceUrls(seenUrls, LocalDateTime.now());
                log.info("刷新 last_seen_at：本批出现 {} 条，命中已有在招岗位 {} 条", seenUrls.size(), touched);
            } catch (Exception e) {
                log.warn("刷新 last_seen_at 失败（不影响本次入库）：{}", e.getMessage());
            }
        }

        // T116：按平台 ID 命中的行要单独刷（它们的 source_url 与本批给的 URL 不同，
        // 上面那一步按 URL 匹配不到）。去重后再发：同一批里同一个岗位出现两次很常见。
        // 与上一步同样"失败只 WARN"——last_seen_at 是下架判定的输入，下次采集会再刷。
        if (!seenHitIds.isEmpty()) {
            List<Long> distinctHitIds = seenHitIds.stream().distinct().toList();
            try {
                int touched = jobMapper.touchSeenByIds(distinctHitIds, LocalDateTime.now());
                log.info("[T116] 刷新 last_seen_at（按平台 ID）：命中 {} 条，命中已有在招岗位 {} 条",
                        distinctHitIds.size(), touched);
            } catch (Exception e) {
                log.warn("[T116] 按 id 刷新 last_seen_at 失败（不影响本次入库）：{}", e.getMessage());
            }
        }

        // T92：可信度预计算放在循环**之后**，而且必须放在技能存完之后。
        //
        // 两个原因，都是硬约束：
        //  1. 上下文（技能数 / 同名岗位数 / spider_log 全集）是全表查询，
        //     放进循环就是"入库 30 条 = 90 次全表扫描"；
        //  2. 更关键的是**算早了会算错**：岗位还没 id、技能还没写，
        //     评估器看到技能数 0 就会命中 NO_SKILL_TAGS，落一个跟实际不符的结论。
        //     这是静默错误 —— 不报错，只是这条岗位的等级从此一直是错的。
        if (!insertedJobs.isEmpty()) {
            credibilityPersistence.computeAndPersistAll(insertedJobs);
        }

        // T92：有岗位真正入库 —— 筛选项（可能多了新城市/新行业）与统计都过期了，
        // 推荐池更必须 bump，否则 match-service 会把"没这批新岗位"的旧结果继续返回。
        // 只有真的插进去了才失效：一次全是重复的采集不该让全站缓存白重建。
        if (inserted > 0) {
            jobCache.evictOnJobChange();
            jobCache.bumpPoolVersion();
        }

        if (!failures.isEmpty()) {
            log.warn("本次入库失败明细: {}", failures);
        }

        SearchResult.DetailMeta detail = searchMeta == null
                ? SearchResult.DetailMeta.EMPTY : searchMeta.getDetail();

        log.info("入库完成：拉取 {} 条，新增 {} 条，重复 {} 条，失败 {} 条"
                        + "（其中新增带 JD {} 条，老岗位补 JD {} 条；详情 attempted/failed={}/{}；薪资解析累计成功 {} / 失败 {}）",
                pulled, inserted, duplicated, failed, withJdCount, backfilled,
                detail.getAttempted(), detail.getFailed(),
                salaryParsedTotal.get(), salaryFailedTotal.get());

        IngestResponse response = new IngestResponse(pulled, inserted, duplicated, failed, withJdCount, backfilled);
        response.setGuardRejected(guardResult.getRejected());
        // T158：把采集端的 detail 自述原样交出去 —— 批量补 JD 之后，这是"到底花了几次详情额度"
        // 唯一还能数得准的来源（Java 侧只发了一次 HTTP，没有逐条可数）。
        response.setDetailAttempted(detail.getAttempted());
        response.setDetailFailed(detail.getFailed());
        response.setAborted(detail.getAborted());
        response.setFirstJdError(detail.getFirstJdError());
        return response;
    }

    /**
     * T112/A：判重命中时的 JD 回填（日常采集路径）。
     *
     * <h3>修的是什么</h3>
     * 入库判重（{@code spiderLogMapper.countByUrlHash}）命中后原本直接 {@code continue}，
     * 既不插入也不更新 ⇒ <b>重采老岗位永远补不上 JD</b>，带 JD 采集（withDetail）
     * 只对"全新岗位"有效。实测（2026-10-24，status=1）：boss 371 条只有 16 条有 JD，
     * 缺 355；zhilian 490 缺 463；liepin 599 缺 358。这个数不会因为多跑几轮采集而下降。
     *
     * <h3>写的条件（三个都必须成立）</h3>
     * <ol>
     *   <li>本次 item 带 JD，且长度 ≥ {@link #JD_MIN_LENGTH}；</li>
     *   <li>库里那一行（按 {@code source_url} 定位）的 {@code jd_text} 为空或短于阈值；</li>
     *   <li>UPDATE 影响行数 &gt; 0（即第 2 条在库里真的成立 —— 由 SQL 的 WHERE 兜底，
     *       不是靠这里的内存判断，避免并发下"判断通过但已被别人写过"）。</li>
     * </ol>
     *
     * <h3>为什么"库里已有 JD 就不写"</h3>
     * 不是保守，是两害相权：新采到的正文未必比旧的完整（详情页有折叠、有风控时的半截响应），
     * 而每次重采都改一遍会让 diff 全是噪声、让"JD 是什么时候进来的"无从追溯。
     * 唯一值得写的场景就是"原来没有"。
     *
     * <h3>出错怎么办</h3>
     * 一律降级成 {@code duplicated}，<b>不</b>计入 {@code failed}：这条岗位本来就不打算写库，
     * 回填失败既不破坏已有数据，也不影响本批其它行。记 WARN，下一次采集还会再试
     * —— 补 JD 是幂等的，重试零成本。
     *
     * @return true = 真的补写成功（调用方计 {@code backfilled}）
     */
    private boolean tryBackfillJd(BossJobItem item, LocalDateTime seenAt) {
        // resolveJdText 与新增路径共用同一份取值逻辑（description 优先、raw_text.jd 兜底），
        // 不另写一套，否则会出现"新增能取到、回填取不到"的分叉。
        JdPayload jd = resolveJdText(item);
        if (jd.text() == null || jd.text().length() < JD_MIN_LENGTH) {
            // 本次没带 JD（或不达标）—— 没有可写的东西，按重复处理。
            return false;
        }
        String url = item.getSourceUrl().trim();
        try {
            int rows = jobMapper.backfillJdBySourceUrl(url, jd.text(), jd.source(), seenAt, JD_MIN_LENGTH);
            if (rows > 0) {
                log.info("[T112/A] 老岗位补 JD：{}（{} 字符，来源 {}，影响 {} 行）",
                        item.getTitle(), jd.text().length(), jd.source(), rows);
                return true;
            }
            return false;
        } catch (Exception e) {
            log.warn("[T112/A] 补 JD 失败（该条按重复处理，下次采集会重试）：{} -> {}",
                    item.getTitle(), e.getMessage());
            return false;
        }
    }

    /**
     * T116：判重命中（按平台岗位 ID）时的 JD 回填。
     *
     * <h3>为什么不能复用 {@link #tryBackfillJd}</h3>
     * 那个方法按 {@code source_url} 定位行，而 T116 之后"命中"的典型形态恰恰是
     * <b>本次 URL 与库里那行不一样</b>（带参数/换协议/换路径）。按 URL 定位会更新 0 行，
     * 于是每次重采都白跑一趟、JD 永远补不上 —— 而且是静默的（返回 0，日志也不报错）。
     *
     * <h3>与 T112/A 的语义差异</h3>
     * 写的内容一样（只在库里没有合格 JD 时写），差别只有定位方式：这里是 id。
     * 复用 {@link JobMapper#backfillJdById}（T112/B 那个），它<b>不写 last_seen_at</b> ——
     * 这正是对的：last_seen_at 由调用方统一在批末按 id 刷（{@code touchSeenByIds}），
     * 一条命中两次也只刷一次，不会出现同一批里两个不同的时间点。
     *
     * <h3>出错怎么办</h3>
     * 与 T112/A 一致：一律降级成 {@code duplicated}，不计 {@code failed}。
     * 回填是幂等的，下次采集会再试。
     *
     * @param jobId 命中行的 id
     * @return true = 真的补写成功（调用方计 {@code backfilled}）
     */
    private boolean tryBackfillJdById(Long jobId, BossJobItem item) {
        JdPayload jd = resolveJdText(item);
        if (jd.text() == null || jd.text().length() < JD_MIN_LENGTH) {
            return false;
        }
        try {
            int rows = jobMapper.backfillJdById(jobId, jd.text(), jd.source(), JD_MIN_LENGTH);
            if (rows > 0) {
                log.info("[T116] 命中岗位 {} 补 JD：{}（{} 字符，来源 {}）",
                        jobId, item.getTitle(), jd.text().length(), jd.source());
                return true;
            }
            return false;
        } catch (Exception e) {
            log.warn("[T116] 按 id 补 JD 失败（该条按重复处理，下次采集会重试）：{} -> {}",
                    item.getTitle(), e.getMessage());
            return false;
        }
    }

    /**
     * T163：这条采集结果能提供的 {@code security_id}，<b>只对 boss 生效</b>。
     *
     * <p>为什么在这里判平台而不是在写入点判：写入点有三处（新插入、按 id 命中、
     * 按 URL 命中），每处都判一次就是三份可能漂移的规则。这里判一次，
     * 三处拿到的要么是"可写的值"要么是 {@code null}（= 没得写）。
     *
     * <p>为什么猎聘/智联必须返回 null：它们不返回这个字段，而
     * {@code PlatformJobItem#toBossJobItem} 是<b>双向</b>转换 —— 万一哪天有人在
     * 某个适配器里顺手把 {@code sourceJobId} 塞进了 {@code securityId}，
     * 这一行就是"用错键调详情"的源头。判平台能把这种误用挡在库外。
     *
     * <h3>超长时返回 null，<b>绝不截断</b>（T163 实测后的决定）</h3>
     * 实测 270 条真实 item：min 224 / 中位 328 / max 332，而工单原写的 255
     * 会吃掉 90.4%（见 {@code afterEnd/sql/t163_job_security_id.sql} 的文件头）。
     * 列最终定 varchar(512)。
     *
     * <p>对超过 512 的值，截断是<b>最坏</b>的处理：截出来的是一个"看起来对但错"的键，
     * 拿它调详情可能拉到<b>别的岗位</b>，也可能 404 —— 而后者的现象与"岗位真的没了"
     * 完全一样，会把 notFound 这个口径污染掉（那是本单用来衡量收益的指标）。
     * 所以超长一律写 NULL 并 WARN，让"这一条没有键"保持可见、可解释。
     */
    private String securityIdOf(BossJobItem item, String itemSource) {
        if (item == null || itemSource == null || !Platforms.BOSS.equalsIgnoreCase(itemSource.trim())) {
            return null;
        }
        String raw = item.getSecurityId();
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (value.length() > SECURITY_ID_MAX_LENGTH) {
            log.warn("[T163] security_id 超长，按 NULL 入库（截断会得到错键，比没有更糟）："
                            + "length={}（列宽上限 {}），title={}，url={}",
                    value.length(), SECURITY_ID_MAX_LENGTH,
                    item.getTitle(), item.getSourceUrl());
            return null;
        }
        return value;
    }

    /**
     * T163：把 {@code security_id} 补进<b>已被判重命中</b>的那一行（只在原值为空时写）。
     *
     * <h3>为什么命中的行也要写</h3>
     * 存量 519 条 boss 行的这一列全是 NULL（T163 之前根本没这一列）。
     * 只写"新插入"的话，本单的核心收益（补 JD 不再重搜）对存量一条都不成立 ——
     * 而存量恰恰是补 JD 的全部对象（新插入的行本来就带 JD 或刚采过）。
     *
     * <h3>为什么"只在空时写"</h3>
     * 与 T112 补 JD 同一条纪律：能刷新的字段才刷新，不能确认的不要覆盖。
     * 同一行的 security_id 在平台上是不是会变，我们<b>没有</b>实测证据；
     * 而无条件覆盖的代价是"一条本来能用的键被一次异常采集换成坏键"，
     * 那是静默失效。SQL 里 {@code AND (security_id IS NULL OR security_id = '')} 就是这个闸。
     *
     * <h3>失败为什么不抛</h3>
     * 与 {@code tryBackfillJdById} 一致：补写是"顺带变好"，失败不该让一条本来
     * 判重成功的记录变成 failed。记 WARN，下一次采集还会再试（幂等、零成本）。
     *
     * @param jobId      命中的行 id
     * @param securityId 本次可用的值；{@code null} = 没什么可写（非 boss / 采集端没给）
     * @return true = 真的写了 1 行
     */
    private boolean fillSecurityIdById(Long jobId, String securityId) {
        if (jobId == null || jobId <= 0 || securityId == null) {
            return false;
        }
        try {
            int rows = jobMapper.updateSecurityIdIfAbsent(jobId, securityId);
            if (rows > 0) {
                log.info("[T163] 命中岗位 {} 补写 security_id（{} 字符，用于后续补 JD 直连）",
                        jobId, securityId.length());
            }
            return rows > 0;
        } catch (Exception e) {
            log.warn("[T163] 按 id 补写 security_id 失败（不影响本条判重结论，下次采集会重试）：{} -> {}",
                    jobId, e.getMessage());
            return false;
        }
    }

    /**
     * T163：{@code spider_log} 命中（按 URL 判重）时补写 {@code security_id}。
     *
     * <p>这一路没有行 id —— 它只证明了"这个 URL 采过"。所以定位用 URL，
     * 与 T116 的自愈逻辑（{@code updateSourceJobIdBySourceUrl}）是同一套思路：
     * 能免得下次再走一遍旧路。失败同样只 WARN。
     */
    private boolean fillSecurityIdBySourceUrl(String sourceUrl, String securityId) {
        if (sourceUrl == null || sourceUrl.isBlank() || securityId == null) {
            return false;
        }
        try {
            int rows = jobMapper.updateSecurityIdBySourceUrl(sourceUrl, securityId);
            if (rows > 0) {
                log.info("[T163] 按 URL 补写 security_id：{}（{} 字符）", sourceUrl, securityId.length());
            }
            return rows > 0;
        } catch (Exception e) {
            log.warn("[T163] 按 URL 补写 security_id 失败（不影响本条判重结论，下次采集会重试）：{} -> {}",
                    sourceUrl, e.getMessage());
            return false;
        }
    }

    /**
     * 这条记录最终会被写成哪个 source（T116 抽出来的，供判重与写库共用同一份）。
     *
     * <p>规则与 {@link #convertToJob} 完全一致：单条 item 自带 source 时以它为准，
     * 否则用本批的统一来源；再按列宽截断到 30。
     *
     * <p>抽成一个方法而不是在两处各写一遍：判重用的 source 与插入时写的 source
     * 一旦不一致，就是"永远命中不了"的静默失效 —— 复用同一个方法能让这种漂移不可能发生。
     */
    private String resolveItemSource(BossJobItem item, String defaultSource) {
        String source = (item.getSource() != null && !item.getSource().isBlank())
                ? item.getSource() : defaultSource;
        return truncate(source, 30);
    }

    /**
     * 从粘贴文本里提取 JSON 数组。
     *
     * <p>导出的采集结果常混着命令行输出（进度条、日志行等），所以不能直接
     * 拿去反序列化。这里截取第一个 '[' 到最后一个 ']' 之间的内容，
     * 把前后杂质都丢掉。
     */
    private List<BossJobItem> parseRawText(String rawText) {
        int start = rawText.indexOf('[');
        int end = rawText.lastIndexOf(']');
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("文本里没找到 JSON 数组，内容需要以 [ 开始、以 ] 结束");
        }

        String json = rawText.substring(start, end + 1);
        try {
            List<BossJobItem> items = objectMapper.readValue(
                    json, new TypeReference<List<BossJobItem>>() {});
            if (items == null || items.isEmpty()) {
                throw new IllegalArgumentException("JSON 数组是空的，没有可入库的记录");
            }
            return items;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("JSON 解析失败：" + e.getOriginalMessage());
        }
    }

    /**
     * T151：按平台取适配器，把这一轮的搜索交给它。
     *
     * <h3>为什么转换发生在这一层</h3>
     * scraper 出口是统一的 {@link PlatformJobItem}，而下面的入库循环（判重、Guard、
     * 字段截断、JD 取值、技能落库）全部建立在 {@link BossJobItem} 上。
     * T151 的目标是"把平台差异挤出编排层"，<b>不是</b>重写一条 2000 行的入库链路 ——
     * 所以转换点刻意只设两处（这里、JD 回填入口），其余一行不动。
     * 两个方向的字段映射是否丢东西由 {@code PlatformJobItemTest} 逐字段锚住。
     *
     * <h3>失败语义</h3>
     * {@link PlatformScraper#search} 遇到整站失败（风控/限流/采集端不可达）会直接抛出，
     * 这里<b>不吞</b>：异常一路冒到 Controller，与改造前 {@code bossApiClient} 抛出的
     * 行为完全一致（整批不入库、接口返回错误）。把它改成"返回空列表"会让
     * "账号被封"看起来像"今天没数据"。
     */
    private SearchResult searchViaScraper(IngestRequest request) {
        PlatformScraper scraper = scraperRegistry.require(request.getPlatform());
        SearchResult result = scraper.search(SearchCommand.from(request));
        log.info("[T151] 平台 {} 搜索完成：{}，转成入库模型 {} 条",
                scraper.platform(), result, result.size());
        return result;
    }

    /**
     * 确定本批数据的来源标识。
     *
     * <p>优先级：<b>显式 source &gt; 采集端 item.source &gt; platform &gt; boss</b>。
     *
     * <p>为什么 platform 要参与兜底：T23 之前这里是无条件写 "boss"，
     * 换成智联采集后如果不改，智联抓来的岗位会被标成 boss —— 那是来源造假，
     * 会让"各来源条数"统计、spider_log 溯源、跨平台去重全部失真。
     */
    private static String resolveSource(IngestRequest request) {
        if (request == null) {
            return Platforms.BOSS;
        }
        if (request.getSource() != null && !request.getSource().isBlank()) {
            return request.getSource().trim();
        }
        String platform = request.getPlatform();
        return (platform == null || platform.isBlank()) ? Platforms.BOSS : platform.trim();
    }

    /**
     * raw_text 落库：保留平台原始 JSON，并在末尾附上平台返回的**职位描述正文**（若有）。
     *
     * <p><b>正文有两个落点，各管一件事</b>：{@code job.jd_text} 是给人看/给统计算的正文
     * （见 {@link #resolveJdText}），这里的追加只是让 raw_text 保持"平台返回了什么就存什么"的
     * 原始凭证形态。T103 之前正文只能藏在 raw_text 里（因为 description 是标签串），
     * 现在它有正经的列了。
     *
     * <p>注意：追加之后 raw_text 不再是合法 JSON，所以 t103 / t100 那种
     * "从 raw_text.jd 回填"的 SQL 兜不到这类行 —— 不需要兜，入库时已经直接写了 jd_text。
     */
    private String mergeRawText(BossJobItem item) {
        String raw = item.getRawText();
        String desc = item.getDescription();
        if (desc == null || desc.isBlank()) {
            return raw;
        }
        // T165：标记本体收成常量，提取侧（extractJdFromRawText）要按同一个字符串定位。
        // 两边各写一份字面量的话，改一处不改另一处 = 提取静默失效（只返回 null，不报错）。
        String marker = "\n\n" + PLATFORM_DESC_MARKER + "\n";
        return (raw == null ? "" : raw) + marker + desc;
    }

    /**
     * T149：把薪资原文解析成三列（{@code salary_min_k / salary_max_k / salary_interval}）。
     *
     * <p>三条分支的含义必须分清，否则会把"面议"当成"解析坏了"：
     * <ul>
     *   <li>{@code PARSED} —— 三列都写值；</li>
     *   <li>{@code NEGOTIABLE}（面议 / 空串）—— 三列留 NULL，<b>不是问题、不计数</b>。
     *       平台就是没给数字，写 0 会变成"真实 0 薪"；</li>
     *   <li>{@code FAILED}（有数字但解析不出）—— 三列同样留 NULL（宁可不筛也不能写脏值），
     *       但<b>必须计数 + 打日志</b>。这是唯一需要人来看的分支。</li>
     * </ul>
     */
    private void applySalaryStruct(Job job, String rawSalary) {
        SalaryParser.Result result = SalaryParser.analyze(rawSalary);
        switch (result.status()) {
            case PARSED -> {
                SalaryParser.Salary salary = result.value();
                job.setSalaryMinK(salary.minK());
                job.setSalaryMaxK(salary.maxK());
                job.setSalaryInterval(salary.interval().code());
                salaryParsedTotal.incrementAndGet();
            }
            case FAILED -> {
                long failed = salaryFailedTotal.incrementAndGet();
                log.debug("[SALARY] 解析失败，三列写 NULL（累计 {} 条）：raw={}", failed, rawSalary);
            }
            case NEGOTIABLE -> {
                // 面议 / 空：三列保持 NULL。刻意不写任何占位值。
            }
        }
    }

    private Job convertToJob(BossJobItem item, String defaultSource) {
        // 采集端返回的文本长度不可控，逐字段按数据库列宽截断，
        // 否则会出现 "Data too long for column 'welfare'" 这类入库失败。
        Job job = new Job();
        // 单条 item 自带 source 时以它为准（采集端最清楚这条来自哪），
        // 否则用本批的统一来源（见 resolveSource）。与判重用的是同一个方法，不会漂。
        job.setSource(resolveItemSource(item, defaultSource));
        job.setSourceUrl(item.getSourceUrl());
        // T116：判重键的另一半。抽不出就是 null（该行退回 URL hash 判重，
        // 唯一索引对 NULL 放行，不会挡住它）。
        job.setSourceJobId(SourceJobIdExtractor.extract(item.getSourceUrl()));
        // T163：BOSS 的 security_id 一并落库 —— 它是详情接口唯一认的引用键，
        // 存下来之后补 JD 不必再"按标题重搜定位"（那一步的命中率实测只有 13%）。
        // 只对 boss 写：猎聘/智联根本不返回这个字段，写别的值进来等于拿错的键
        // 去调详情（详见 Job#securityId 的注释）。
        job.setSecurityId(securityIdOf(item, job.getSource()));
        job.setTitle(truncate(item.getTitle(), 100));
        job.setCompanyName(truncate(item.getCompany(), 50));
        job.setCity(truncate(buildCity(item), 20));
        job.setSalaryRange(truncate(item.getSalary(), 30));
        // T149：薪资结构化 —— 入库时就把三列算好，而不是让 SQL 在每次查询时 REGEXP。
        // 位置刻意放在 truncate 之后：解析的必须是**真正落库的那串**，
        // 否则会出现"原文被截断、三列按未截断的算"的静默错位（salary_range 只有 30 位，
        // 实际数据最长 14 字符，不会触发，但顺序不能靠"不会触发"来保证）。
        applySalaryStruct(job, item.getSalary());
        job.setExperienceRequired(truncate(item.getExperience(), 30));
        job.setEducationRequired(truncate(item.getEducation(), 30));
        // 采集端给的 key 叫 scale（BOSS 的 brandScaleName），落库列叫 company_scale，
        // 只在这一层做名字映射——不改 DTO 字段名，否则导入模式解析历史 JSON 会丢值。
        job.setIndustry(truncate(item.getIndustry(), 50));
        job.setCompanyScale(truncate(item.getScale(), 30));
        job.setWelfare(truncate(joinList(item.getWelfare()), 100));
        // T103：一列两用的拆分点。
        //   description 只放结构化标签串 —— T19 的 JobDescriptionParser 靠它解析融资阶段、
        //   招聘方身份，掺进 JD 正文会让等级判定偏移（静默错误，不报错只是结论变了）；
        //   JD 正文单独进 jd_text，并记下来源，方便回答"这段正文是哪来的"。
        job.setDescription(buildDescription(item));
        JdPayload jd = resolveJdText(item);
        job.setJdText(jd.text());
        job.setJdSource(jd.source());
        job.setRawText(mergeRawText(item));
        job.setStatus(1);
        // T102：新入库 = 刚刚在列表里被看到过，下架判定的起算点就从这一刻开始。
        job.setLastSeenAt(LocalDateTime.now());
        job.setMissCount(0);

        LocalDateTime now = LocalDateTime.now();
        // 采集端不返回发布时间，这里用采集时刻填充。
        // 否则 published_at 全为 NULL，列表按它倒序排等于没排。
        job.setPublishedAt(now);
        job.setCreatedAt(now);
        job.setUpdatedAt(now);
        return job;
    }

    /**
     * job 表没有 district 字段，这里把城市与区县合并到 city。
     * 注意 BOSS 的区县名常常已经带城市前缀（如 城市"长沙" + 区县"长沙县"），
     * 直接拼接会得到"长沙长沙县"，所以区县已包含城市名时只取区县。
     */
    private String buildCity(BossJobItem item) {
        String city = item.getCity() == null ? "" : item.getCity().trim();
        String district = item.getDistrict() == null ? "" : item.getDistrict().trim();

        if (district.isEmpty()) {
            return city;
        }
        if (city.isEmpty() || district.startsWith(city)) {
            return district;
        }
        return city + district;
    }

    /**
     * 用结构化信息拼一段摘要（30~50 字）。
     *
     * <p>搜索结果本身不含 JD 正文，这是**标签串**，不是 JD。
     * T103 起它只写 {@code job.description}，JD 正文一律走 {@link #resolveJdText}：
     * 之前 T100 让它"过短时改塞 raw_text.jd"，把标签串和正文混进了同一列，
     * 结果是数据质量面板把长标签串也算成有 JD（修前 boss 121 条、zhilian 56 条）。
     */
    private String buildDescription(BossJobItem item) {
        StringBuilder sb = new StringBuilder();
        appendIfNotBlank(sb, "行业", item.getIndustry());
        appendIfNotBlank(sb, "规模", item.getScale());
        appendIfNotBlank(sb, "融资阶段", item.getStage());
        appendIfNotBlank(sb, "招聘者", item.getBossName());
        appendIfNotBlank(sb, "职位", item.getBossTitle());
        appendIfNotBlank(sb, "技能", joinList(item.getSkills()));
        return sb.toString();
    }

    /**
     * JD 正文与它的来源（{@code job.jd_text} + {@code job.jd_source}）。
     *
     * <p>用一个 record 而不是两个方法：正文与来源是同一份判断的两个结果，
     * 拆成两次查找会出现"正文算出一份、来源算出另一份"的不一致（而且白跑一遍提取）。
     */
    private record JdPayload(String text, String source) {
        private static final JdPayload EMPTY = new JdPayload(null, null);
    }

    /**
     * 决定这条岗位的 JD 正文（T103）。
     *
     * <p><b>取值顺序</b>：
     * <ol>
     *   <li>请求里明确的 JD 字段（{@code BossJobItem.description}，智联的检索响应自带）
     *       —— 先过一遍 {@link #isJdLike}，像 JD 才收，来源记 {@code detail}；</li>
     *   <li>否则从 {@code raw_text} 里挖（猎聘塞在 {@code jd} 字段、智联塞在
     *       {@code jobDetailData.position.desc.description} 或尾部块标记之后），
     *       来源记 {@code raw_fallback} —— 它确实是"从原始凭证里回退出来的"，
     *       记成 detail 会让人以为采集端给了正经的 JD 字段。</li>
     * </ol>
     *
     * <p><b>为什么不再往 description 里回退</b>：那一列现在是纯标签串。
     * 一旦 JD 混进去，"有没有 JD"这个口径就永远算不准 —— 而这正是 T103 要修的问题。
     *
     * <p>两处都取不到就返回 {@link JdPayload#EMPTY}（null/source null），
     * 前端详情页对 null 不渲染"职位描述"区块，与之前没有正文时的行为一致。
     */
    private JdPayload resolveJdText(BossJobItem item) {
        // 1) 采集端明确给的正文（T166：与 raw_fallback 共用 prepareJdText 这一层）
        String fromField = item.getDescription();
        if (fromField != null && !fromField.isBlank()) {
            String text = prepareJdText(fromField);
            if (isJdLike(text)) {
                return new JdPayload(text, "detail");
            }
            // 不像 JD 就丢掉，**绝不能塞回 description**（那会污染 T19 的解析输入）。
            // 记一条日志是为了排障：某个来源的 description 字段语义变了，日志里能看出来。
            log.debug("采集端 description 不像 JD，已丢弃: title={}, len={}",
                    item.getTitle(), text.length());
        }

        // 2) raw_text 兜底（猎聘用 jd 字段，智联用 jobDetailData / 尾部块标记）
        return jdFromRawText(item.getRawText());
    }

    /**
     * T165：把"一段 raw_text"判成一份可落库的正文（提取 + 截断 + 质量门）。
     *
     * <p>抽成独立方法只为一件事：<b>入库与回填必须用同一套判据</b>。
     * 回填（{@link #runLocalRawExtraction}）手里没有 {@code BossJobItem}，
     * 只有从库里查出来的 raw_text —— 如果那里再抄一份"提取 + isJdLike"，
     * 两份判据迟早分叉，表现是"日常入库补不上的，批量也补不上"，而没有人能一眼看出来。
     *
     * @return 合格正文 + 来源 {@code raw_fallback}；取不到 / 不像 JD 时返回 {@link JdPayload#EMPTY}
     */
    private JdPayload jdFromRawText(String rawText) {
        String jd = extractJdFromRawText(rawText);
        if (jd != null && !jd.isBlank()) {
            // T166：智联/猎聘塞在 raw_text 里的是富文本，入库前与 detail 走同一个净化层
            String text = prepareJdText(jd);
            if (isJdLike(text)) {
                return new JdPayload(text, "raw_fallback");
            }
        }
        return JdPayload.EMPTY;
    }

    /**
     * 这段文字像不像 JD 正文（T103 口径，与 t103_job_jd_text.sql 的 SQL 判定一一对应）。
     *
     * <p>两个条件<b>任一成立</b>即算像：
     * <ul>
     *   <li>含 {@code 岗位职责 / 任职要求 / 工作职责 / 职位描述} 之一 —— 最硬的证据；</li>
     *   <li>长度 ≥ {@link #JD_MIN_LENGTH} 且不以标签前缀开头 —— 长正文未必写小标题
     *       （实测猎聘 JD 开头常是"关于岗位…"这种段落）。</li>
     * </ul>
     *
     * <p><b>反例同样重要</b>：{@code 行业：通信设备；规模：2000-5000人；招聘者：龚先生}
     * 可能超过 80 字，但它<b>以标签前缀开头</b>，所以不算 JD。
     * 只按长度判会把长标签串当成正文写进 jd_text —— 那是本任务明令禁止的。
     */
    private static boolean isJdLike(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        for (String kw : JD_KEYWORDS) {
            if (text.contains(kw)) {
                return true;
            }
        }
        if (text.trim().length() < JD_MIN_LENGTH) {
            return false;
        }
        String head = text.trim();
        for (String prefix : TAG_PREFIXES) {
            if (head.startsWith(prefix)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 从 raw_text 里取 JD 正文（T100，T165 加智联口径）。
     *
     * <p>四种形态都要兼容，<b>按"证据强度"从高到低</b>排：
     * <ol>
     *   <li>猎聘：<b>单个对象</b> {@code {"jd": "...", "job": {...}}} —— 顶层就有正文字段；</li>
     *   <li>智联：<b>单个对象</b>，正文在 {@code jobDetailData.position.desc.description}
     *       （键路径实测见 {@link #ZHILIAN_DESC_PATH}）；</li>
     *   <li>非 JSON：{@link #mergeRawText} 在原始 JSON 末尾追加过
     *       {@code --- 职位描述正文（平台返回）---} 一段纯文本，取标记<b>之后</b>的全部内容；</li>
     *   <li>非 JSON 兜底：正则抠 {@code "jd": "..."}（被截断、但 jd 字段还在的猎聘老行）。</li>
     * </ol>
     *
     * <p><b>为什么标记分支排在正则之后</b>：猎聘的 raw_text 既有 {@code jd} 字段、
     * 又可能被追加过标记（{@link #mergeRawText} 对任何带 description 的 item 都追加）。
     * 把标记提到前面，会让猎聘的取值从"jd 字段"变成"追加的那段" —— 那是顺手改了别家平台的口径，
     * 本单不干。实测智联这 448 行的 raw_text 里 {@code "jd":} 出现次数为 <b>0</b>
     * （SQL 计数见 t165 报告），所以二者不会打架。
     *
     * <p><b>标记缺失一律返回 null，不许拿整条 raw_text 冒充</b>：raw_text 是原始 JSON，
     * 整条塞进 jd_text 会同时污染"有没有 JD"的统计和 T19 的解析输入 —— 而且长度动辄 10KB，
     * 一眼看过去"都有 JD"，实际全是报文。这条纪律由单测 T165-3 锁住。
     */
    private String extractJdFromRawText(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return null;
        }
        String text = rawText.trim();
        try {
            JsonNode root = objectMapper.readTree(text);
            // ① 猎聘：顶层 jd
            JsonNode jd = root.path("jd");
            if (jd.isTextual() && !jd.asText().isBlank()) {
                return jd.asText();
            }
            // ② T165 智联：jobDetailData.position.desc.description
            JsonNode zhilianDesc = root;
            for (String key : ZHILIAN_DESC_PATH) {
                zhilianDesc = zhilianDesc.path(key);
            }
            if (zhilianDesc.isTextual() && !zhilianDesc.asText().isBlank()) {
                return zhilianDesc.asText();
            }
        } catch (Exception ignore) {
            // 不是合法 JSON（被追加过正文 / 被截断），交给下面的标记与正则
        }
        Matcher matcher = JD_FIELD_PATTERN.matcher(text);
        if (matcher.find()) {
            // JSON 里是字面 \n、\" 两个字符，还原成真实字符再入库，
            // 否则用户看到的是 "岗位职责：\n1、…" 这种带转义符的原文。
            String unescaped = matcher.group(1)
                    .replace("\\r\\n", "\n").replace("\\n", "\n")
                    .replace("\\t", "\t").replace("\\\"", "\"").replace("\\\\", "\\");
            if (!unescaped.isBlank()) {
                return unescaped;
            }
        }
        // ③ T165 智联：尾部块标记之后的文本
        int markerAt = text.indexOf(PLATFORM_DESC_MARKER);
        if (markerAt >= 0) {
            String after = text.substring(markerAt + PLATFORM_DESC_MARKER.length()).trim();
            // 标记在、后面是空 → 返回 null（不是"返回空串"）。
            // 空串会被上游当成"取到了但太短"，日志里看不出是标记后面没东西。
            return after.isEmpty() ? null : after;
        }
        return null;
    }

    /**
     * T166：JD 正文入库前的<b>唯一</b>净化入口（detail 与 raw_fallback 共用这一层）。
     *
     * <p>调用点只有两处 —— {@link #resolveJdText} 的 description 分支与
     * {@link #jdFromRawText}（后者同时被日常入库和 T165 的本地提取回填复用），
     * 所以"入库洗过、回填没洗"这种分叉在结构上就不成立。
     *
     * <p>顺序是<b>先洗标签再截断</b>：反过来会按"带标签的长度"截到 16000，
     * 把一条 15500 字带 6000 字标签的正文多切掉一截正文。
     */
    private String prepareJdText(String raw) {
        return truncate(htmlToPlainText(raw), MAX_JD_TEXT_CHARS);
    }

    /**
     * T166：把一段可能带 HTML 的 JD 洗成纯文本。
     *
     * <p>口径：块级标签 → 换行，其余标签剥掉，常见实体反转义，行内空白折叠，
     * 连续空行 ≤2 个换行。**只删标签与排版噪声，不动正文文字**。
     *
     * <p><b>为什么外层是一个"跑到不动点"的循环</b>：实体反转义可能再造出标签或实体
     * （{@code &lt;div&gt;} 一轮后是真的 {@code <div>}，{@code &amp;nbsp;} 一轮后是
     * {@code &nbsp;}）。只跑一轮，则"洗一次"与"洗两次"结果不同 —— 一次性回填的
     * "跑第二次 updated=0"就变成了运气，而不是性质。这里最多三轮收敛，实测一轮即稳定，
     * 三轮是给"实体套实体"留的余量，不是常态开销。
     *
     * <p>包级可见（不是 private）：一次性回填 {@code T166JdHtmlBackfillTest} 与单测
     * 必须调用**同一个实现**，否则回填洗的和入库洗的是两份逻辑，验收等于没验。
     */
    static String htmlToPlainText(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String current = raw;
        for (int round = 0; round < 3; round++) {
            String next = htmlToPlainTextOnce(current);
            if (next.equals(current)) {
                return next;
            }
            current = next;
        }
        return current;
    }

    /** {@link #htmlToPlainText} 的单轮实现（保证 {@code f(f(x)) == f(x)} 由外层收敛负责）。 */
    private static String htmlToPlainTextOnce(String text) {
        // 标记字符是内部用的，正文里真的有就先去干净，免得和边界标记混淆
        String s = text.replace(String.valueOf(JD_LINE_BREAK), "")
                .replace(String.valueOf(JD_PARA_BREAK), "");
        s = JD_HTML_COMMENT_PATTERN.matcher(s).replaceAll("");
        // ① 块级标签 → 边界标记（先不写死 \n，见 JD_LINE_BREAK 注释）
        s = replaceBlockTags(s);
        // ② 相邻边界合成一个（段落级优先）
        Matcher run = JD_TAG_BREAK_RUN_PATTERN.matcher(s);
        StringBuilder merged = new StringBuilder(s.length());
        while (run.find()) {
            String hit = run.group();
            run.appendReplacement(merged, Matcher.quoteReplacement(
                    hit.indexOf(JD_PARA_BREAK) >= 0 ? "\n\n" : "\n"));
        }
        run.appendTail(merged);
        s = merged.toString();
        // ③ 其余标签整体剥掉（含属性），标签内的文字保留
        s = JD_ANY_TAG_PATTERN.matcher(s).replaceAll("");
        // ④ 单个边界标记落地
        s = s.replace(String.valueOf(JD_PARA_BREAK), "\n\n")
                .replace(String.valueOf(JD_LINE_BREAK), "\n");
        // ⑤ 实体反转义
        s = decodeHtmlEntities(s);
        // ⑥ 换行归一 + 逐行去首尾空白、行内多空格折叠
        s = s.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = s.split("\n", -1);
        StringBuilder sb = new StringBuilder(s.length());
        for (String line : lines) {
            String cleaned = JD_INLINE_SPACE_PATTERN.matcher(line).replaceAll(" ").trim();
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(cleaned);
        }
        // ⑦ 连续空行折叠到最多 1 个空行（≤2 个换行），再去掉整体首尾空白
        s = JD_BLANK_LINES_PATTERN.matcher(sb.toString()).replaceAll("\n\n");
        return s.trim();
    }

    /**
     * T166：块级标签按"它是哪种边界"打标记。
     *
     * <p>三档语义：{@code td/th} 是行内单元格（换成空格，别把一行表格拆散）；
     * {@code div/li/tr} 是行边界；{@code p/标题/引用} 是段落边界（留一个空行）。
     * {@code br} 是最硬的换行，直接写 {@code \n}。
     */
    private static String replaceBlockTags(String text) {
        Matcher matcher = JD_BLOCK_TAG_PATTERN.matcher(text);
        StringBuilder out = new StringBuilder(text.length());
        while (matcher.find()) {
            boolean closing = !matcher.group(1).isEmpty();
            String tag = matcher.group(2).toLowerCase(Locale.ROOT);
            String replacement;
            if ("br".equals(tag) || "hr".equals(tag)) {
                replacement = "\n";
            } else if ("td".equals(tag) || "th".equals(tag)) {
                replacement = " ";
            } else if (JD_PARAGRAPH_TAGS.contains(tag)) {
                replacement = String.valueOf(JD_PARA_BREAK);
            } else if (JD_LINE_TAGS.contains(tag)) {
                // 条目类：开标签断行、闭标签不断 —— 相邻条目之间正好一个换行
                replacement = closing ? "" : String.valueOf(JD_LINE_BREAK);
            } else {
                // div / ul / ol / table / section / …：容器两侧都算边界，靠合并兜住重复
                replacement = String.valueOf(JD_LINE_BREAK);
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** T166：单遍实体反转义；不认识的实体<b>原样保留</b>（宁可留着让人看见，也不要悄悄吃掉）。 */
    private static String decodeHtmlEntities(String text) {
        Matcher matcher = JD_ENTITY_PATTERN.matcher(text);
        StringBuilder out = new StringBuilder(text.length());
        while (matcher.find()) {
            String body = matcher.group(1);
            String replacement = JD_NAMED_ENTITIES.get(body.toLowerCase(Locale.ROOT));
            if (replacement == null && body.startsWith("#")) {
                replacement = decodeNumericEntity(body);
            }
            matcher.appendReplacement(out,
                    Matcher.quoteReplacement(replacement == null ? matcher.group(0) : replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** 数字实体（{@code &#160;} / {@code &#xA0;}）；越界或代理区返回 null（保持原样）。 */
    private static String decodeNumericEntity(String body) {
        try {
            boolean hex = body.length() > 2
                    && (body.charAt(1) == 'x' || body.charAt(1) == 'X');
            int codePoint = hex
                    ? Integer.parseInt(body.substring(2), 16)
                    : Integer.parseInt(body.substring(1));
            if (codePoint <= 0 || codePoint > Character.MAX_CODE_POINT
                    || (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE)) {
                return null;
            }
            return new String(Character.toChars(codePoint));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void appendIfNotBlank(StringBuilder sb, String label, String value) {
        if (value != null && !value.isBlank()) {
            if (sb.length() > 0) {
                sb.append("；");
            }
            sb.append(label).append("：").append(value.trim());
        }
    }

    /**
     * 技能落库：skill_tag 不存在则创建，再写 job_skill 关联。
     */
    private void saveSkills(Long jobId, List<String> skills) {
        if (jobId == null || skills == null || skills.isEmpty()) {
            return;
        }

        // 注意：这里必须按 skill_id 去重，不能只按名称去重！
        //
        // 实测踩坑：BOSS 返回的技能里同时有 "AI" 和 "ai"，字符串不相等，
        // 按名称去重会放行两条；但 MySQL 的 utf8mb4_0900_ai_ci 排序规则
        // **大小写不敏感**，SELECT tag_name='ai' 会命中已插入的 'AI'，
        // 于是两个名字解析出同一个 skill_id，再插 job_skill 就撞
        // uk_job_skill(job_id, skill_id) 报 Duplicate entry '45-65'。
        //
        // 按 skill_id 去重可以天然覆盖大小写、首尾空白、超长截断等所有
        // "名字不同但落库后同一个" 的情况。
        Set<Long> uniqueSkillIds = new LinkedHashSet<>();
        for (String skill : skills) {
            if (skill == null || skill.isBlank()) {
                continue;
            }
            // skill_tag.tag_name 为 varchar(30)，超长截断避免入库报错
            uniqueSkillIds.add(findOrCreateSkillTag(truncate(skill, 30)));
        }

        for (Long skillId : uniqueSkillIds) {
            JobSkill jobSkill = new JobSkill();
            jobSkill.setJobId(jobId);
            jobSkill.setSkillId(skillId);
            jobSkill.setWeight(1);
            jobSkillMapper.insert(jobSkill);
        }
    }

    private Long findOrCreateSkillTag(String name) {
        SkillTag exist = skillTagMapper.selectOne(
                Wrappers.<SkillTag>lambdaQuery()
                        .eq(SkillTag::getTagName, name)
                        .last("LIMIT 1"));

        if (exist != null) {
            return exist.getId();
        }

        SkillTag tag = new SkillTag();
        tag.setTagName(name);
        tag.setCategory("boss");
        skillTagMapper.insert(tag);
        return tag.getId();
    }

    private String joinList(List<String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        return String.join("、", values);
    }

    /**
     * 按数据库列宽截断，防止采集到的长文本把整条记录写崩。
     * 按字符数截断（不是字节），中文不会被切坏。
     */
    private String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }

    // ==================== T113：存量 JD 批量回填（批量定位 + 异步） ====================
    //
    // 与 T112 的差别只有一句话：**一批搜两次，而不是一条搜两次**。
    //
    // T112 实测（2026-10-26，5 条）：344s。拆开看是四笔账：
    //   ① 每条最多 2 次列表请求（标题、公司名）   → 约 60~80s
    //   ② 每条最坏 index+1 次详情，间隔 15~25s    → 占大头
    //   ③ 条与条之间再等 15~25s                   → 约 80s
    //   ④ 3/5 的目标早已下架，6 次搜索全白花       → 零收益
    //
    // 本单对应地改四处：
    //   ① 整页匹配：一次 query 取 15 条，整页与待补列表比对，一页覆盖多个目标；
    //   ② 只给目标打详情：采集端新增 /api/jobs/detail（按 security_id 点名），
    //      从整页索引里取 security_id 直接取，不再为夹在中间的无关岗位陪跑；
    //      ——采集端没升级时自动退回"前缀模式"，功能不退化，只是慢；
    //   ③ 条间停顿删掉：停顿的作用是错开**详情请求**，而详情请求现在是按目标
    //      逐条发的（{@link DetailPacer} 负责 15~25s），不需要再多等一层；
    //   ④ 未命中单独计 {@code notFound}，不计 failed（见 JdBackfillResponse 类注释）。
    //
    // 异步化（工单第 3 条）把"接口挂着等 6 分钟"变成"立即 202 + 轮询"：
    // 提交只做一次 DB 取数，采集跑在**单线程**执行器里 —— 并发提交不会变成并发采集。

    /**
     * 定位搜索的页大小：{@code 1 页 × 15 条}。
     *
     * <p>取 15 而不是更大：它就是 BOSS 列表的一页，多取要翻页（每次翻页同样有间隔），
     * 而"目标排在 16 位之后"这种情况靠公司名再搜一次通常能救回来。
     */
    private static final int LOCATE_PAGE_SIZE = 15;

    /**
     * 每组（平台+城市）最多发起几次<b>定位</b>搜索（T113 工单：每批最多 2 次）。
     *
     * <p>为什么是 2 而不是 1：BOSS 的搜索对标题和公司名同样有效，而同一公司的岗位
     * 常常挨在一起 —— 标题搜不到时换公司名，命中率明显更高。
     * 为什么不再多：第 3 次开始边际收益接近 0（T112 实测 3/5 未命中的都是真下架），
     * 而每次都是实打实的请求与风控暴露。
     */
    private static final int MAX_LOCATE_SEARCHES_PER_GROUP = 2;

    /**
     * 降级（前缀）模式下，一次详情轮最多覆盖到页面的第几条。
     *
     * <p><b>为什么必须设上限</b>：前缀模式要为"目标之前的每一条"都打一次详情。
     * 目标排第 14 位就是 14 次详情 × 15~25s ≈ 5 分钟，比 T112 还慢。
     * 8 条 ≈ 2.5 分钟是"还能忍"的上限；超出的目标直接记 failed 并说明是预算不够
     * （不是岗位没了 —— 这两种必须分开，见 notFound 的口径）。
     *
     * <p><b>这个常量只在采集端没升级时起作用</b>。升级后走 per_id 路径，不存在陪跑。
     */
    private static final int MAX_DETAIL_PREFIX_FALLBACK = 8;

    /** 不传 limit 时的默认条数。 */
    private static final int DEFAULT_BACKFILL_LIMIT = 20;

    /** 单次请求的条数硬上限。 */
    private static final int MAX_BACKFILL_LIMIT = 50;

    /** 详情获取方式（与 {@link JdBackfillResponse#getDetailMode()} 取值一致）。 */
    private static final String DETAIL_MODE_NONE = "none";
    private static final String DETAIL_MODE_PER_ID = "per_id";
    private static final String DETAIL_MODE_PREFIX = "batch_prefix";

    /**
     * T120：按<b>库里存的平台岗位 ID</b> 直取详情，<b>一次搜索都不发</b>。
     *
     * <p>为什么不是复用 {@code per_id}：两者的差别正是本单要修的东西 ——
     * {@code per_id} 的 id（BOSS 的 {@code security_id}）<b>只能从搜索结果里拿到</b>，
     * 所以那条路必须先搜；而这里的 id 在库里就有。把它们显示成同一个模式，
     * 管理员看到 {@code per_id} 就会以为"还是搜过一遍"，然后按"每批 2 次搜索"去对账，
     * 怎么都对不上。
     */
    private static final String DETAIL_MODE_DIRECT = "direct_platform_id";

    /**
     * T163：按<b>库里存的 {@code security_id}</b> 直取详情，<b>一次搜索都不发</b>。
     *
     * <p>为什么不复用 {@code per_id}：那个模式的历史含义是"搜过一次、从结果里拿到了键"，
     * 所以它对账口径是"每批 ≤2 次搜索 + N 次详情"。本模式是 0 次搜索 —— 混成一个值，
     * 管理员看到 {@code per_id} 会以为又搜了，然后按 2 次搜索去核对，怎么都对不上。
     *
     * <p>也不复用 {@code direct_platform_id}：那个是猎聘"按平台岗位 ID 点开"，
     * 键在 {@code source_job_id}；这里是 BOSS"按加密引用换详情"，键在 {@code security_id}。
     * 两种键、两种限流档位（3~5s vs 15~25s），显示成同一个值等于把排障信息抹掉。
     */
    private static final String DETAIL_MODE_DIRECT_SECURITY = "direct_security_id";

    /**
     * T165：本批走"本地从 raw_text 提取"（智联）。
     *
     * <p>为什么不复用 {@link #DETAIL_MODE_NONE}：那个值是"检索响应自带正文"，
     * 前提是<b>刚搜过</b>（searchCalls ≥ 1）。本单这一支是 searchCalls=0、detailCalls=0，
     * 数据来自库里已有的 raw_text。用同一个值会让"这批到底出网了没有"这个问题
     * 在报表上失去答案，而它正是本单的核心口径。
     */
    private static final String DETAIL_MODE_LOCAL_RAW = "local_raw_text";

    /**
     * 回填任务的进度登记处（T113）。
     *
     * <p>字段声明放在这一段而不是类顶部：{@code @RequiredArgsConstructor} 按
     * "final 且未初始化"收集构造参数，<b>与声明位置无关</b>，所以可以把一组只服务于
     * 本功能的字段和它们的说明放在一起，不必再把类顶部的字段列表拉长。
     */
    private final JdBackfillTaskRegistry taskRegistry;

    /** 两次详情之间的强制间隔（15~25s）。抽成 Bean 的理由见 {@link DetailPacer} 类注释。 */
    private final DetailPacer detailPacer;

    /**
     * T147：每日采集页数额度（预占 - 结算）。
     *
     * <p>回填是"两条采集路径"里的一条（另一条是管理端采集任务），两条都记同一本账 ——
     * 只记一条等于给另一条留后门，而风控看的是平台被访问了多少页，不问从哪个按钮进来。
     */
    private final CrawlBudgetService crawlBudgetService;

    /**
     * T123：每累积多少条"待标记下架"，做一次对照探测。
     *
     * <p>默认 5（工单给定）。做成可配置<b>只为反例验收服务</b> ——
     * 验收第 3 条要求"把对照探测指向一个已知过期 id，跑一批，一条都不标记"，
     * 而真实数据里一批 10 条未必凑得满 5 条过期。命令行 {@code --t123.offline-guard.probe-every=1}
     * 就能把闸门压到"每 1 条探一次"，让这条防守在少量样本上也能被实测到。
     *
     * <p>非 final：{@code @RequiredArgsConstructor} 只收 final 字段，所以它不是构造参数，
     * 单元测试里 {@code @InjectMocks} 不用为它准备 mock（字段初始值就是默认值）。
     */
    @Value("${t123.offline-guard.probe-every:5}")
    private int offlineProbeEvery = 5;

    /**
     * T123：强制指定的对照岗位 id（空 = 自动挑）。
     *
     * <p><b>它不是一个业务开关，是反例验收的把手</b>：正常运行时留空，
     * 对照岗位由"本批成功过的 id → 库里最近成功采到 JD 的在招行"依次挑。
     * 验收时把它指向一个<b>已知过期</b>的 id（如 {@code 80508611}），整批就必须 abort 且 0 行被标记。
     *
     * <p>为什么不在代码里临时改判据来验：那样验完必须改回来，而"改回来了没有"
     * 只能靠人记 —— 上一轮就有过改回来忘了的回滚事故。配置项留痕、可重复执行。
     */
    @Value("${t123.offline-guard.probe-job-id:}")
    private String offlineProbeJobId = "";

    /**
     * 回填执行器：<b>单线程 + 无界队列</b>。
     *
     * <p><b>单线程是硬约束，不是省事</b>：并发跑两个回填任务 = 两倍的详情并发，
     * 而 BOSS 详情在 4~6s 间隔下就已经吃软限流。1 个线程 + 队列让"提交多个任务"
     * 退化成<b>排队</b>而不是并发 —— 这个性质由执行器结构保证，不依赖调用方自觉
     * （管理员连点两次按钮是很常见的事）。
     *
     * <p>daemon 线程：不阻止 JVM 退出。队列无界：排 3 个已经很多了，
     * 有界队列在拒绝时还得处理 {@code RejectedExecutionException}，徒增一条没人测的分支。
     */
    private final ExecutorService backfillExecutor = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(),
            runnable -> {
                Thread thread = new Thread(runnable, "jd-backfill");
                thread.setDaemon(true);
                return thread;
            });

    /** 服务关闭时中断在跑的任务（已落库的 JD 有效，不需要回滚）。 */
    @PreDestroy
    void shutdownBackfillExecutor() {
        backfillExecutor.shutdownNow();
    }

    // ---------- 对外入口 ----------

    @Override
    public JdBackfillResponse backfillJd(JdBackfillRequest request) {
        List<JdBackfillTarget> targets = resolveBackfillTargets(request);
        JdBackfillTaskRegistry.TaskState state = taskRegistry.newTransient(targets.size());
        // T147：先预占再跑。同步入口跑在请求线程里，预占失败会直接抛到 Controller，
        // 由它翻成"今日详情页已用 132/150…"——任务根本不会启动，也就不存在"跑了一半没额度"。
        // T165：预占条数改成"预计真的会打平台详情页的条数"（见 platformBoundCount）。
        // T168：并且按平台分组 —— 一个批次可以跨平台，一本账装不下三种上限。
        runSafely(targets, state, reserveForBackfill(platformBoundCount(targets), state.taskId()));
        return toResponse(state);
    }

    @Override
    public JdBackfillSubmitResponse submitBackfillJd(JdBackfillRequest request) {
        // 取数是同步做的（一次 SELECT，毫秒级）：这样 202 里的 total 是准的，
        // 前端第一帧就能显示「已完成 0/5」。真正慢的部分（采集）才进后台。
        List<JdBackfillTarget> targets = resolveBackfillTargets(request);
        JdBackfillTaskRegistry.TaskState state = taskRegistry.create(targets.size());

        // T147：预占同样在**请求线程**里做，且在建任务之后 —— 预占单要能反查到 taskId。
        // 失败时把这个刚建的状态标成 aborted 再抛：前端如果已经在轮询，
        // 打开进度页能看到"额度不足，任务未启动：…"，而不是一个永远 running 的幽灵任务。
        List<ReserveResponse> hold;
        try {
            // T165：与同步入口同一口径（本地提取的条目不占详情页额度）。
            // T168：按平台分开预占（智联那一组通常直接是空 map —— 它一条详情都不打）。
            hold = reserveForBackfill(platformBoundCount(targets), state.taskId());
        } catch (RuntimeException e) {
            state.finish(JdBackfillTaskStatus.ABORTED, abbreviate("额度不足，任务未启动：" + e.getMessage(), 300));
            throw e;
        }

        boolean queued = isExecutorBusy();
        backfillExecutor.execute(() -> runSafely(targets, state, hold));

        JdBackfillSubmitResponse response = new JdBackfillSubmitResponse();
        response.setTaskId(state.taskId());
        response.setTotal(targets.size());
        response.setStatus(JdBackfillTaskStatus.RUNNING);
        response.setPollUrl("/api/job/admin/jobs/backfill-jd/" + state.taskId());
        if (queued) {
            response.setNote("已排队：前一个回填任务还在跑（采集必须串行，不会写坏数据，只是要等）");
        }
        log.info("[T113] 受理回填任务 {}：{} 条{}", state.taskId(), targets.size(), queued ? "（排队中）" : "");
        return response;
    }

    @Override
    public JdBackfillTaskStatus getBackfillTask(String taskId) {
        JdBackfillTaskRegistry.TaskState state = taskRegistry.find(taskId);
        // 查不到就回 null，由 Controller 翻成 404。**不要**回一个全 0 的空对象 ——
        // 前端会把它当成"跑完了但一条都没处理"，而真相是"任务不存在/已过期"。
        return state == null ? null : state.snapshot();
    }

    /** 执行器是否还压着活（用于在受理回执里说明"你排在第几个"）。 */
    private boolean isExecutorBusy() {
        if (backfillExecutor instanceof ThreadPoolExecutor pool) {
            return pool.getActiveCount() > 0 || !pool.getQueue().isEmpty();
        }
        return false;
    }

    // ---------- T147：每日额度 预占 / 结算 ----------

    /**
     * T165：本批<b>预计真的会发一次平台详情请求</b>的条数，<b>按平台分开</b>（= 每个平台该预占的详情页数）。
     *
     * <p><b>为什么不能直接用 {@code targets.size()}</b>：T165 起回填里多了一支
     * "一条请求都不发"的路径（智联：本地从 raw_text 提取）。按条数预占等于
     * 让一次<b>零消耗</b>的任务先占掉 448 页额度 —— 详情页上限只有 150（配置项），
     * 于是这类批次会被自己的预占拒掉，报"今日【BOSS直聘】详情页已用 0/150，本次需要 448 页"。
     * 这条文案本身没有错，但它描述的成本根本不存在。
     *
     * <p>两处排除，都是<b>确定性</b>的（不是估算）：
     * <ul>
     *   <li>已有合格 JD 的行 —— {@code runBatch} 的第一道闸就会 skipped，一次请求都不发；</li>
     *   <li>平台没有详情端点的行 —— 走 {@link #runLocalRawExtraction}，一次请求都不发。</li>
     * </ul>
     *
     * <p><b>T168：为什么必须按平台分组，而不是只给一个总数</b>：
     * 一个回填批次<b>可以跨平台</b>（{@code jobIds} 直接指定时，库里 boss/猎聘/智联的行会混在一批）。
     * 只算总数就只能预占一本账 —— 一本账装不下三种上限（60/150、120/300、120/150），
     * 而且会把"智联那一批 0 成本的 JD"算成猎聘的开销。分组之后：
     * 智联那组根本不会被预占（它一条详情都不打），boss 组按 boss 的额度卡，
     * 猎聘组按猎聘的额度卡 —— 三本账各管各的。
     *
     * <p>返回 {@link LinkedHashMap}：顺序稳定（按目标出现顺序），
     * 结算时"多平台批次依次冲抵"要依赖这个顺序才能可复现。
     *
     * <p><b>为什么这里要 catch 住能力探测的异常</b>：本方法在预占之前跑，而
     * {@code scraperRegistry.require()} 对未知平台会抛。那个异常以前发生在
     * {@code runBatch} 里面（由 {@code runSafely} 收成 aborted + 明细），
     * 挪到预占之前会让它变成"任务都没建就 500"，性质完全变了。
     * 所以探测失败时<b>按"会花页数"计</b>（宁可多占，不可少占 —— 与结算的
     * "宁可少干活，不可超支"同方向），异常仍留在原来的位置抛。
     */
    private Map<String, Integer> platformBoundCount(List<JdBackfillTarget> targets) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (JdBackfillTarget target : targets) {
            if (target.getJdLen() != null && target.getJdLen() >= JD_MIN_LENGTH) {
                continue;
            }
            try {
                if (hasNoDetailEndpoint(target)) {
                    continue;
                }
            } catch (RuntimeException e) {
                // 未知平台 / 适配器缺失：算作"要花页数"，让它在 runBatch 里照原样报错
            }
            // 归一到规范名再计数：目标行的 source 可能是 zhipin 这种别名，
            // 而额度账本按 boss 记 —— 不归一就会预占到一个永远对不上的平台名上。
            counts.merge(Platforms.normalize(target.getSource()), 1, Integer::sum);
        }
        return counts;
    }

    /**
     * 回填任务的额度预占口径（工单「决策已定」）：
     * <pre>
     *   list_pages   = 0        # 回填没有列表页（定位用的搜索不计入，见下）
     *   detail_pages = count    # 每条目标岗位 = 一次详情
     * </pre>
     *
     * <p><b>为什么回填的 list_pages 记 0</b>：回填确实会发搜索（{@code locate} 定位岗位），
     * 但那是"为了打详情而必须的寻址"，数量随分组走、且上限只有每目标 2 次
     * （{@code MAX_LOCATE_SEARCHES_PER_GROUP}）。把它计进列表页额度会让
     * "今天还能刷几页列表"这个数字变得不可预测 —— 而列表页额度是给**采集任务**用的。
     * 代价是回填的定位搜索不计费，这一点在报告里明确写出。
     *
     * @param counts  每个平台预计会打平台详情的条数（T165/T168：{@link #platformBoundCount}，
     *                不是 {@code targets.size()} —— 见那个方法的注释）。key 是规范平台名。
     * @param taskRef 回填任务 id，仅用于让预占单能反查到任务
     * @return 空列表 = 没有要花的页数（空批 / 全走本地提取），调用方按"无预占"处理
     */
    private List<ReserveResponse> reserveForBackfill(Map<String, Integer> counts, String taskRef) {
        if (counts == null || counts.isEmpty()) {
            // 空批：没有要花的页数。**不要**在这里发一张 0 页的预占单 ——
            // 服务端会拒绝（预占页数不能都为 0），而且空单只会让账本变脏。
            return List.of();
        }
        List<ReserveResponse> holds = new ArrayList<>();
        Long userId = currentUserId();
        try {
            for (Map.Entry<String, Integer> entry : counts.entrySet()) {
                int detailPages = entry.getValue() == null ? 0 : entry.getValue();
                if (detailPages <= 0) {
                    continue;
                }
                ReserveRequest request = new ReserveRequest();
                // T168：每个平台一张预占单。一张单只能对一个平台结算，
                // 混在一张单里就没有"退回哪个平台"的答案了。
                request.setPlatform(entry.getKey());
                request.setListPages(0);
                request.setDetailPages(detailPages);
                request.setPurpose("backfill");
                request.setTaskRef(taskRef);
                request.setUserId(userId);
                ReserveResponse hold = crawlBudgetService.reserve(request);
                if (hold != null) {
                    // 单测里 crawlBudgetService 是 mock，默认返回 null —— 这里跳过而不是塞 null，
                    // 免得结算时对 null 解引用（那会变成"测试里全是 NPE"的噪声）。
                    holds.add(hold);
                }
            }
        } catch (RuntimeException e) {
            // 多平台批次的中途失败：前面几个平台已经预占成功、额度已经扣了，
            // 而整批**一条都不会跑**（异常会一路抛到 Controller，任务不启动）。
            // 不退回去的话，这些额度会一直扣到明天零点 —— 用户只看到"今天额度莫名其妙少了一截"。
            releaseQuietly(holds, taskRef);
            throw e;
        }
        return holds;
    }

    /**
     * 把已预占但决定不跑的单原样退回（失败只记日志，不掩盖原始异常）。
     *
     * <p>用 {@code finish(id, 0, 0)} 而不是"删单"：预占单是审计痕迹，
     * 删掉就查不出"这笔额度曾经被占用过又退回来了"。结算成 0 页 = 全额退回且留痕。
     */
    private void releaseQuietly(List<ReserveResponse> holds, String taskRef) {
        for (ReserveResponse hold : holds) {
            try {
                crawlBudgetService.finish(hold.getReservationId(), 0, 0);
                log.info("[T168] 回填未启动，已退回预占额度：taskId={}, 平台={}, 详情 {} 页, 预占单={}",
                        taskRef, hold.getPlatform(), hold.getDetailPagesReserved(), hold.getReservationId());
            } catch (RuntimeException e) {
                log.warn("[T168] 回填未启动，但退回预占失败（额度按预占全额计，不退回）："
                                + "taskId={}, 平台={}, 预占单={}, 原因={}",
                        taskRef, hold.getPlatform(), hold.getReservationId(), e.getMessage());
            }
        }
    }

    /**
     * 结算预占（不抛异常）。
     *
     * <p><b>为什么吞掉结算异常</b>：结算失败绝不能让"回填已经写完的 JD"看起来像失败 ——
     * 数据是好的，只是账没对上。这时额度按<b>预占全额</b>计（服务端不退款），
     * 方向是保守的（宁可少干活，不可超支），所以只需 warn + 一条可查的日志。
     *
     * <p><b>为什么 actual 还要 min 一次</b>：回填的"降级路径"（{@code batch_prefix}）
     * 一次搜索会顺带取前 N 条详情（{@code MAX_DETAIL_PREFIX_FALLBACK}），
     * 内部计数（{@code detailCalls}）可能**大于**目标条数。直接上报会触发
     * {@code BROWSER_REPORT_INVALID}（实际 > 预占），而那本该是"有人在改上报数据"的告警 ——
     * 不能让它被一条正常的降级路径常态化污染。所以这里封顶到预占数，
     * 并**在日志里如实写出**"内部计数超了"，不掩盖。
     *
     * <p><b>T168：多平台批次怎么把"总实际用量"分摊到几张单上</b>：
     * 状态里只有<b>一个</b>总数（{@code detailCalls}），没有"这一条是哪个平台的详情"。
     * 所以按预占单的顺序依次冲抵：每张单最多结到自己的预占数，剩下的给下一张。
     * 这样做的三条性质：
     * <ul>
     *   <li><b>总额守恒</b>：Σ 本次结算 = min(总数, Σ 预占)，一分不多一分不少；</li>
     *   <li><b>不越界</b>：单平台结算不超过自己的预占（否则会被服务端判成"上报超过预占"）；</li>
     *   <li><b>可复现</b>：顺序由 {@code platformBoundCount} 的 LinkedHashMap 决定，
     *       同样的输入永远得到同样的分摊结果。</li>
     * </ul>
     * 已知的局限：单平台批次之外，"谁多花了几条"无法精确归因（可能把猎聘的
     * 第 11 条算到了智联头上）。这不会造成超支，只影响"退款退到哪个平台"的精度；
     * 要做到精确归因得让采集端按平台回报详情次数，那是另一件事（记在报告里）。
     */
    private void settleQuietly(JdBackfillTaskRegistry.TaskState state, List<ReserveResponse> holds) {
        if (holds == null || holds.isEmpty()) {
            return;
        }
        JdBackfillTaskStatus snapshot = state.snapshot();
        int counted = snapshot.getDetailCalls();
        int totalReserved = holds.stream().mapToInt(ReserveResponse::getDetailPagesReserved).sum();
        if (counted > totalReserved) {
            StringBuilder detail = new StringBuilder();
            for (ReserveResponse hold : holds) {
                if (detail.length() > 0) {
                    detail.append(',');
                }
                detail.append(hold.getPlatform()).append(':').append(hold.getDetailPagesReserved());
            }
            log.warn("[T168] 回填内部详情计数 {} 超过预占合计 {}（降级路径会一次多取几条），"
                            + "按预占全额结算、不退款：taskId={}, 各平台预占={}",
                    counted, totalReserved, state.taskId(), detail);
        }
        int remaining = Math.min(counted, totalReserved);
        for (ReserveResponse hold : holds) {
            int reserved = hold.getDetailPagesReserved();
            int actual = Math.min(reserved, Math.max(0, remaining));
            remaining -= actual;
            try {
                crawlBudgetService.finish(hold.getReservationId(), 0, actual);
            } catch (RuntimeException e) {
                log.warn("[T168] 结算失败，额度按预占全额计（不退回）：taskId={}, 平台={}, 预占单={}, 原因={}",
                        state.taskId(), hold.getPlatform(), hold.getReservationId(), e.getMessage());
            }
        }
    }

    /**
     * 当前请求线程的 userId（解不出就返回 null → 服务端归到系统池 0）。
     *
     * <p>为什么不用 Spring Security 的上下文：本项目不用它做鉴权
     * （见 common 的 {@code TokenAuth}：三处手写解析统一成一个工具类）。
     * 直接从 {@code Authorization} 头解，口径与 {@code AdminOnlyAuthFilter} 完全一致。
     *
     * <p>为什么允许返回 null：{@code backfillJd} 也可能被测试/脚本直接调用（无请求上下文）。
     * 那种情况下记在系统池 0 上，而不是"跳过预占"—— 跳过等于给脚本开后门。
     */
    private static Long currentUserId() {
        try {
            ServletRequestAttributes attributes =
                    (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attributes == null) {
                return null;
            }
            return TokenAuth.userId(attributes.getRequest().getHeader("Authorization"));
        } catch (IllegalStateException e) {
            // 没有请求上下文（后台线程/单测）。不是错误，按系统池记账即可。
            return null;
        }
    }

    /**
     * 跑一个批次，<b>异常一律收敛成 {@code aborted}</b>，不往外抛。
     *
     * <p>为什么不抛：异步任务里抛出去只会进 JVM 的未捕获处理器，前端永远看不到
     * {@code running} 以外的状态（任务看起来卡死）。收敛后至少能拿到"已处理 N 条 +
     * 中断原因"，而且已写进库的 JD 有效（每条独立提交），重跑幂等。
     */
    private void runSafely(List<JdBackfillTarget> targets, JdBackfillTaskRegistry.TaskState state,
                          List<ReserveResponse> holds) {
        long startedAt = System.currentTimeMillis();
        try {
            runBatch(targets, state);
            state.finish(JdBackfillTaskStatus.DONE, null);
        } catch (Exception e) {
            log.error("[T113] 回填批次中断（已处理的部分已落库，可重复调用，不会覆盖已有 JD）", e);
            state.finish(JdBackfillTaskStatus.ABORTED, abbreviate("批次中断：" + e.getMessage(), 300));
        } finally {
            // T147：**无论成功、中断还是异常**都要结算。
            // 放在 finally 的理由很直接：漏结算 = 预占的额度永远退不回来，
            // 而"额度用光了"这种事用户只会觉得是系统坏了，不会想到"上次任务崩了没退钱"。
            settleQuietly(state, holds);
        }
        JdBackfillTaskStatus snapshot = state.snapshot();
        log.info("[T113] 回填结束 task={} 状态={} 完成={}/{} 成功={} 跳过={} 未找到={} 失败={} 搜索={}次 详情={}条 耗时={}s",
                snapshot.getTaskId(), snapshot.getStatus(), snapshot.getDone(), snapshot.getTotal(),
                snapshot.getUpdated(), snapshot.getSkipped(), snapshot.getNotFound(), snapshot.getFailed(),
                snapshot.getSearchCalls(), snapshot.getDetailCalls(),
                (System.currentTimeMillis() - startedAt) / 1000);
    }

    /**
     * 把内部状态翻成对外响应。
     *
     * <p>同步入口与异步入口共用这一份 —— 这是"最终响应与同步结果一致"能成立的原因：
     * 它不是两段代码算出来的两个结果，而是同一个状态对象的两种呈现。
     */
    private JdBackfillResponse toResponse(JdBackfillTaskRegistry.TaskState state) {
        JdBackfillTaskStatus snapshot = state.snapshot();
        JdBackfillResponse response = new JdBackfillResponse();
        response.setRequested(snapshot.getTotal());
        response.setUpdated(snapshot.getUpdated());
        response.setSkipped(snapshot.getSkipped());
        response.setNotFound(snapshot.getNotFound());
        response.setFailed(snapshot.getFailed());
        response.setMarkedOffline(snapshot.getMarkedOffline());
        response.setDetailMode(snapshot.getDetailMode());
        response.setSearchCalls(snapshot.getSearchCalls());
        response.setDetailCalls(snapshot.getDetailCalls());
        response.setSearchedQueries(state.queriesSnapshot());
        response.setElapsedMs(snapshot.getElapsedMs());
        response.setNote(snapshot.getNote());
        response.setDetails(snapshot.getItems());
        return response;
    }

    // ---------- 批次编排 ----------

    /**
     * 一个批次的全部工作：先做零成本的三态判定，再按"平台 + 城市"分组去采集。
     *
     * <p>为什么按"平台 + 城市"分组而不是整批一起搜：搜索请求必须带 city，而库里的岗位
     * 散落在不同城市（长沙岳麓区 / 长沙雨花区 / 广州黄埔区…）。拿不属于目标城市的
     * 搜索结果去匹配，等于要求平台返回别的城市的岗位 —— 那是白搜一次。
     * 同一城市内的岗位则共用一次搜索。
     *
     * <h3>T120：猎聘不进"重搜分组"，走单条直取</h3>
     * 猎聘的详情页可以<b>按 job_id 直接点开</b>，而 {@code job.source_job_id} 里就有这个 id
     * （T116 已 100% 回填）。所以对猎聘来说"标题 + 公司名各搜 1 页、找到同 URL 才算命中"
     * 这套定位逻辑是纯粹的浪费：一次搜索能顶 5 次详情，而且搜不到还会被误记成 notFound
     * （岗位明明还在，只是搜不出来）。
     *
     * <h3>T165：没有详情能力的平台（智联）不进任何采集路径，走本地提取</h3>
     * 见 {@link #runLocalRawExtraction} —— 它的入参是"库里已经有的 raw_text"，
     * 一条平台请求都不发。
     */
    private void runBatch(List<JdBackfillTarget> targets, JdBackfillTaskRegistry.TaskState state) {
        List<JdBackfillTarget> pending = new ArrayList<>();
        // T120：能按库里 ID 直取的（猎聘）。单独成列，不参与分组，也不发搜索。
        List<JdBackfillTarget> directTargets = new ArrayList<>();
        // T163：库里已经有 security_id 的（BOSS）。同样不参与分组、不发搜索 ——
        // 这是本单要修的那 13%：以前它们必须先"标题/公司各搜一页"才拿得到这个键。
        List<JdBackfillTarget> securityIdTargets = new ArrayList<>();
        // T165：没有详情能力的平台（智联）。只读库里的 raw_text，不发任何请求。
        List<JdBackfillTarget> localExtractTargets = new ArrayList<>();
        for (JdBackfillTarget target : targets) {
            // 幂等第一道闸：库里已有合格 JD 就根本不去采集。
            // 既省额度，也让"重复调用不覆盖已有 JD"这条承诺在代码层成立，
            // 而不是仅靠 SQL 的 WHERE 兜（两道闸，任一道都够用）。
            if (target.getJdLen() != null && target.getJdLen() >= JD_MIN_LENGTH) {
                state.add(JdBackfillResponse.Detail.skipped(target.getId(), target.getJdLen(),
                        "已有 JD（" + target.getJdLen() + " 字符），不覆盖"));
                continue;
            }
            // T165：没有详情能力的平台（智联）在**任何采集分支之前**就分流走。
            // 位置很关键：它必须在 isDirectDetailPlatform / hasStoredSecurityId 之后判吗？
            // 不用 —— 那两个条件对智联恒为假（detailCapability=NONE），
            // 所以放前放后等价；放在这里是因为"这个平台压根不去采集"这件事比"怎么采集"更靠前。
            // 反过来，如果漏了这一支，智联会掉进下面的重搜分组 —— 那才是一次真实的平台请求。
            if (hasNoDetailEndpoint(target)) {
                localExtractTargets.add(target);
                continue;
            }
            // T120：直取平台的门槛比"重搜平台"低一档 —— 它不需要 title（不搜）、
            // 也不需要 source_url（ID 在 source_job_id 里）。所以这两道闸只能在分流之后判，
            // 判早了会把一条"其实补得动"的猎聘岗位记成 failed。
            if (isDirectDetailPlatform(target)) {
                directTargets.add(target);
                continue;
            }
            // T163：同上，门槛也低一档 —— 有 security_id 就不需要 title/source_url 了
            // （不搜索，也不拿 URL 对暗号）。这一步必须放在下面两道 failed 闸<b>之前</b>：
            // 否则一条"标题被清空但键还在"的行会被记成 failed，而它明明补得动。
            if (hasStoredSecurityId(target)) {
                securityIdTargets.add(target);
                continue;
            }
            if (target.getSourceUrl() == null || target.getSourceUrl().isBlank()) {
                state.add(JdBackfillResponse.Detail.failed(target.getId(),
                        "缺少 source_url，无法与采集结果对上"));
                continue;
            }
            if (target.getTitle() == null || target.getTitle().isBlank()) {
                state.add(JdBackfillResponse.Detail.failed(target.getId(),
                        "缺少 title，没有可用的搜索关键词"));
                continue;
            }
            pending.add(target);
        }

        // T123：本批的"过期→下架"闸门。**一批一个实例** —— 复用会让上一批的
        // "连续 2 条"计数漏进下一批，闸门就形同虚设。
        // 只有猎聘直取那条路会往里塞候选（详见 runDirectDetails 的注释）。
        ExpiredOfflineGuard offlineGuard = new ExpiredOfflineGuard(
                jobMapper, Platforms.LIEPIN, offlineProbeEvery, offlineProbeJobId);

        // 直取那一批先跑：它一条搜索都不发，跟分组无关，也不会影响后面任何状态。
        if (!directTargets.isEmpty()) {
            try {
                runDirectDetails(directTargets, state, offlineGuard);
                // T123：**统一写库放在这里**，不在逐条循环里写。
                // 循环里写的话，中途发现"被风控"时已经写进去的下架撤不回来
                // （没有"改回上线"的业务语义），所以只能先攒着、最后一次性提交。
                flushOfflineGuard(offlineGuard, state);
            } finally {
                // T123 兜底：风控/其它异常会把流程从中间打出去，那时 flush 根本没跑，
                // 攒下的候选会既不在 offline 也不在 notFound 里（明细凭空少几条）。
                // 这条 finally 只为"记账完整"，不做任何写库 —— 守卫生效时本来就该一条不标。
                drainGuardAsNotFound(offlineGuard, state);
            }
        }
        // T163：有 security_id 的那批**在这里就该跑完**，与分组无关、一条搜索都不发。
        // 位置刻意放在 pending 判空之前：如果一批 10 条全都有 security_id，
        // pending 是空的 —— 若先 return，这 10 条会一条都不处理，而响应里显示
        // requested=10、done=0，看起来像"任务卡住了"。
        if (!securityIdTargets.isEmpty()) {
            runSecurityIdDetails(securityIdTargets, state);
        }
        // T165：没有详情能力的平台（智联）—— 读库里的 raw_text 就地提取，一个请求都不发。
        // 位置与上面两支同理：必须在 pending 判空之前跑完，否则"一批全是智联"时
        // pending 为空直接 return，这 448 条一条都不会被处理，而响应显示 done=0。
        if (!localExtractTargets.isEmpty()) {
            runLocalRawExtraction(localExtractTargets, state);
        }
        if (pending.isEmpty()) {
            return;
        }
        Map<GroupKey, List<JdBackfillTarget>> groups = new LinkedHashMap<>();
        for (JdBackfillTarget target : pending) {
            groups.computeIfAbsent(
                    new GroupKey(platformOf(target), cityOf(target.getCity())),
                    key -> new ArrayList<>()).add(target);
        }
        log.info("[T113] 本批 {} 条待补，分 {} 组（平台+城市）：{}", pending.size(), groups.size(), groups.keySet());
        for (Map.Entry<GroupKey, List<JdBackfillTarget>> entry : groups.entrySet()) {
            runGroup(entry.getKey(), entry.getValue(), state);
        }
    }

    /**
     * 一组的处理：<b>定位（≤2 次搜索）→ 详情</b>。
     *
     * <p>命中的目标按"是被哪个关键词搜到的"归堆：详情轮必须用<b>同一个</b> query 再搜，
     * 否则两次的排序不同，位置就对不上（前缀模式会取错区间）。
     */
    private void runGroup(GroupKey key, List<JdBackfillTarget> group, JdBackfillTaskRegistry.TaskState state) {
        List<JdBackfillTarget> remaining = new ArrayList<>(group);
        Map<String, List<Match>> hitsByQuery = new LinkedHashMap<>();
        List<String> queries = new ArrayList<>();

        // ---- 搜索 1：出现次数最多的那个标题 ----
        String titleQuery = dominantCleanedTitle(remaining);
        if (titleQuery != null) {
            queries.add(titleQuery);
            List<BossJobItem> page = locate(titleQuery, key, state);
            remaining = collectHits(page, remaining,
                    hitsByQuery.computeIfAbsent(titleQuery, query -> new ArrayList<>()));
            log.info("[T113] 标题搜索后命中 {} 条，剩余未命中 {} 条",
                    group.size() - remaining.size(), remaining.size());
        }

        // ---- 搜索 2：仍未命中的，换出现次数最多的公司名 ----
        if (!remaining.isEmpty() && queries.size() < MAX_LOCATE_SEARCHES_PER_GROUP) {
            String companyQuery = dominantCompanyName(remaining);
            if (companyQuery != null && !queries.contains(companyQuery)) {
                queries.add(companyQuery);
                List<BossJobItem> page = locate(companyQuery, key, state);
                remaining = collectHits(page, remaining,
                        hitsByQuery.computeIfAbsent(companyQuery, query -> new ArrayList<>()));
                log.info("[T113] 公司名搜索后仍剩余 {} 条", remaining.size());
            }
        }

        // ---- 两次都没搜到：记 notFound，不算失败 ----
        for (JdBackfillTarget target : remaining) {
            state.add(JdBackfillResponse.Detail.notFound(target.getId(),
                    "重搜未命中：按标题与公司名各搜 1 页（" + LOCATE_PAGE_SIZE + " 条）都没有该岗位，可能已下架"));
        }

        // ---- 详情阶段：按"命中它的关键词"取详情 ----
        for (Map.Entry<String, List<Match>> entry : hitsByQuery.entrySet()) {
            applyForQuery(key, entry.getKey(), entry.getValue(), state);
        }
    }

    // ---------- T120：按库里的平台岗位 ID 直取（猎聘） ----------

    /**
     * 这一批"直取"的岗位：一条搜索都不发，逐条按 ID 取详情。
     *
     * <h3>与 {@link #applyPerId} 的关系</h3>
     * 相同的是"每条只打一次详情、中间隔一个 pause"；不同的是<b>ID 从哪来</b> ——
     * 那边要从搜索结果里取 {@code security_id}，这边直接用库里的 {@code source_job_id}。
     * 所以这里没有 {@code Match}（没有"定位"这回事），失败口径也少了一类
     * "列表没返回 security_id"。
     *
     * <h3>抽不出 ID 记 notFound 而不是 failed</h3>
     * 这不是故障，是"这条本来就直取不了"（库里的 ID 为空且 URL 形态不认识），
     * 而且<b>一个请求都没发</b>。记 failed 会让"失败"这个数字失去报警意义 ——
     * 这是 T113 把 notFound 从 failed 里拆出来的同一条理由。
     *
     * @param group 已通过幂等闸的猎聘目标（可能为空列表，但调用方已判过非空）
     */
    private void runDirectDetails(List<JdBackfillTarget> group, JdBackfillTaskRegistry.TaskState state,
                                  ExpiredOfflineGuard offlineGuard) {
        state.setDetailMode(DETAIL_MODE_DIRECT);
        log.info("[T120] 本批 {} 条 {} 走单条直取（不搜索、不消耗搜索额度）",
                group.size(), group.get(0) == null ? "" : platformOf(group.get(0)));

        int calls = 0;
        for (JdBackfillTarget target : group) {
            PlatformScraper scraper = scraperFor(target);
            // T151：引用键从哪来是"这个平台自己的知识"，由适配器回答（见 detailKey 的注释）。
            // 先问再发：问不出键就一个请求都不发，与改造前"未消耗任何详情额度"的口径一致。
            DetailCommand cmd = detailCommandOf(target, null);
            Optional<String> detailKey = scraper.detailKey(cmd);
            if (detailKey.isEmpty()) {
                state.add(JdBackfillResponse.Detail.notFound(target.getId(),
                        "库里没有 source_job_id，source_url 也抽不出岗位 ID（未消耗任何详情额度）"));
                continue;
            }
            String jobId = detailKey.get();
            // 第一条不等：等的意义是"和上一条拉开间隔"，而第一条前面没有上一条。
            // 与 applyPerId 同一口径 —— 这个数也就是"n 条恰好 n-1 次等待"。
            // T151：等多久是各平台自己的档位（BOSS 15~25s / 猎聘 3~5s），由适配器决定。
            if (calls > 0) {
                scraper.pauseBeforeDetail("detail:job=" + target.getId());
            }
            calls++;
            state.noteDetailCall(1);
            try {
                Optional<PlatformJobItem> got = scraper.detail(cmd);
                if (got.isEmpty()) {
                    // 适配器说过能取详情却给了空 —— 记 failed 而不是静默跳过：
                    // 这条是真实的数据缺口，必须看得见。
                    state.add(JdBackfillResponse.Detail.failed(target.getId(),
                            "平台适配器未返回详情（platform=" + scraper.platform() + "，未写入任何数据）"));
                    continue;
                }
                JdBackfillResponse.Detail detail = applyJd(target, got.get().toBossJobItem());
                // T123：只有"真写进 JD"才算这条岗位还活着（它同时也是对照探测的首选样本）。
                // skipped/failed 都不算 —— skipped 是"处理期间被别人补过"，
                // 说明不了平台侧现在还能不能打开这个详情页。
                if (JdBackfillResponse.Detail.RESULT_UPDATED.equals(detail.getResult())) {
                    offlineGuard.onAlive(target.getId(), jobId);
                } else {
                    offlineGuard.onOtherOutcome();
                }
                state.add(detail);
            } catch (Exception e) {
                if (isRiskControl(e)) {
                    // 限流/风控之下继续发只会加重（铁律：已封禁状态不再请求）。
                    // 记下这一条，然后把整批中止 —— 由 runSafely 收成 aborted。
                    // 注意：这里**不 flush** guard，所以本批攒下的下架候选一条都不会写库。
                    state.add(JdBackfillResponse.Detail.failed(target.getId(),
                            abbreviate("采集端限流/风控，已停止本批：" + e.getMessage(), 200)));
                    throw new IllegalStateException("采集端限流/风控（已停止本批，未继续请求）：" + e.getMessage(), e);
                }
                if (isJobGone(e)) {
                    // 采集端明确说"这条不存在/已下线"。
                    // T123：细分两种 —— 有结构化硬证据的进"待下架"篮子（**先不记账**，
                    // 因为要等最后统一写、写成功才敢说它下架了）；没有证据的仍按 notFound 记，
                    // 因为"证据不足"和"确认过期"在库里是两种处置。
                    if (isExpiredEvidence(e)) {
                        // 注意措辞：这里**还没写库**（统一 UPDATE 在批末），所以说"已标记下架"是错的。
                        // 2026-10-26 验收时就看到过"This looks contradictory"式的明细：
                        // 前缀说已标记、后缀说放弃标记。原因只写证据，结论由 result 字段表达。
                        offlineGuard.onNotFound(target.getId(),
                                abbreviate("平台已无此岗位（" + evidenceOf(e) + "）：" + e.getMessage(), 200),
                                true);
                    } else {
                        offlineGuard.onNotFound(target.getId(),
                                abbreviate("平台已无此岗位：" + e.getMessage(), 200), false);
                        state.add(JdBackfillResponse.Detail.notFound(target.getId(),
                                abbreviate("平台已无此岗位：" + e.getMessage(), 200)));
                    }
                    continue;
                }
                offlineGuard.onOtherOutcome();
                state.add(JdBackfillResponse.Detail.failed(target.getId(),
                        abbreviate("详情请求失败：" + e.getMessage(), 200)));
            }
        }
    }

    /**
     * T163：本批"库里已经有 security_id"的岗位 —— <b>一条搜索都不发</b>，逐条取详情。
     *
     * <h3>它替掉了什么</h3>
     * 改造前 BOSS 的补 JD 是"标题搜一页 → 公司名搜一页 → 在结果里按 URL 找到它 →
     * 取 item.security_id → 调详情"。前两步的成败取决于平台还搜不搜得到这个岗位：
     * 实测三批 updated 4/1/0、notFound 15/18/19（约 13% 命中），而失败里绝大多数是
     * <b>搜不到</b>，不是"详情打不开"。security_id 本就是采集端返回里的字段，
     * T163 把它存进库之后，这条路只剩"调详情"一步。
     *
     * <h3>为什么不复用 {@link #runDirectDetails}</h3>
     * 形似而神不同：
     * <ul>
     *   <li>引用键不同（security_id vs source_job_id）—— 前者由 {@code detailKey} 判定，
     *       这里由 {@link #detailCommandOf} 传进去，所以不需要"先问能不能直取"；</li>
     *   <li><b>不接 T123 的过期下架闸</b>。那个闸的对照探测固定打猎聘（最便宜的一条），
     *       把 BOSS 的 404 混进去，"连续 2 条 NOT_FOUND"就变成了跨平台信号 ——
     *       而两个平台的 404 含义未必相同。BOSS 的 404 到这里仍只记 notFound，
     *       不改 status（保守方向：宁可留着一条死岗，也不误标一条在招的）。</li>
     * </ul>
     *
     * <h3>口径（与 runDirectDetails 逐条对齐）</h3>
     * <ul>
     *   <li>{@code updated} —— 真写进了 JD；</li>
     *   <li>{@code notFound} —— 平台明确说这条没了（{@link PlatformFailures#isJobGone}）；
     *       <b>不是</b> failed：岗位下架是数据损耗，不是故障；</li>
     *   <li>{@code failed} —— 请求失败 / 适配器给了空结果；</li>
     *   <li>{@code skipped} —— <b>这里不会出现</b>。skipped 只表示"已有 JD / 处理期间被别人补过"。
     *       本方法的入参已经过 {@code hasStoredSecurityId} 判过，键一定非空；
     *       若真的为空（调用方改坏了），记 failed 而不是 skipped —— 那是代码缺陷，
     *       让它响，不要用 skipped 把它藏进"正常"里。</li>
     * </ul>
     *
     * @param group 已确认"有 security_id 且没有合格 JD"的目标（非空，调用方判过）
     */
    private void runSecurityIdDetails(List<JdBackfillTarget> group, JdBackfillTaskRegistry.TaskState state) {
        state.setDetailMode(DETAIL_MODE_DIRECT_SECURITY);
        log.info("[T163] 本批 {} 条 {} 走 security_id 直连（不搜索、不消耗翻页额度）",
                group.size(), platformOf(group.get(0)));

        int calls = 0;
        for (JdBackfillTarget target : group) {
            String securityId = target.getSecurityId();
            if (securityId == null || securityId.isBlank()) {
                // 走不到：runBatch 已经判过。留着是为了"分流条件一旦被改坏，这里是响的"。
                state.add(JdBackfillResponse.Detail.failed(target.getId(),
                        "分流错误：目标没有 security_id 却进了直连路径（未发任何请求）"));
                continue;
            }
            PlatformScraper scraper = scraperFor(target);
            // 第一条不等：等的意义是"和上一条拉开间隔"，第一条前面没有上一条。
            // 间隔档位由适配器决定（BOSS 15~25s），不在编排层写死 —— 与 runDirectDetails 同口径。
            if (calls > 0) {
                scraper.pauseBeforeDetail("detail:job=" + target.getId());
            }
            calls++;
            state.noteDetailCall(1);
            try {
                Optional<PlatformJobItem> got = scraper.detail(detailCommandOf(target, securityId));
                if (got.isEmpty()) {
                    state.add(JdBackfillResponse.Detail.failed(target.getId(),
                            "平台适配器未返回详情（platform=" + scraper.platform() + "，未写入任何数据）"));
                    continue;
                }
                state.add(applyJd(target, got.get().toBossJobItem()));
            } catch (Exception e) {
                if (isRiskControl(e)) {
                    // 风控之下继续发只会加重（铁律：已封禁状态不再请求）。
                    // 记下这一条，然后整批中止 —— 由 runSafely 收成 aborted。
                    state.add(JdBackfillResponse.Detail.failed(target.getId(),
                            abbreviate("采集端限流/风控，已停止本批：" + e.getMessage(), 200)));
                    throw new IllegalStateException("采集端限流/风控（已停止本批，未继续请求）：" + e.getMessage(), e);
                }
                if (isJobGone(e)) {
                    // T163：只记 notFound，**不改 status**（不接 T123 的下架闸，理由见方法注释）。
                    state.add(JdBackfillResponse.Detail.notFound(target.getId(),
                            abbreviate("平台已无此岗位：" + e.getMessage(), 200)));
                    continue;
                }
                state.add(JdBackfillResponse.Detail.failed(target.getId(),
                        abbreviate("详情请求失败：" + e.getMessage(), 200)));
            }
        }
    }

    /**
     * T165：本批"平台没有详情端点"的岗位（智联）—— <b>只读库里的 {@code raw_text}，
     * 一个平台请求都不发</b>。
     *
     * <h3>为什么这条路成立</h3>
     * 智联的正文在入库时就跟着原始报文一起存下来了（两个落点）：
     * <ul>
     *   <li>合法 JSON 的行：{@code jobDetailData.position.desc.description}（3 行）；</li>
     *   <li>被 {@link #mergeRawText} 追加过正文的行：{@code --- 职位描述正文（平台返回）---}
     *       标记之后的文本（445 行）。</li>
     * </ul>
     * 实测这 448 行<b>全部</b>含 {@code jobDetailData}，也就是说正文一直在库里，
     * 缺的只是"把它从报文里取出来写进 {@code jd_text}"这一步 —— 而这一步不需要网络。
     *
     * <h3>为什么绝不能改走平台</h3>
     * 智联的 {@code /api/c/jobs/{id}/info} 已 404，求职者侧需要 {@code x-zp-fe-sign} 签名。
     * 把它接进 {@code runDirectDetails} / {@code DetailCapability#BY_PLATFORM_ID} 会踩两件事：
     * <ol>
     *   <li>那条路挂 {@link ExpiredOfflineGuard}：连续的 404 会被当作"岗位已下架"的硬证据，
     *       把 448 条<b>正常在招</b>的岗位标成 {@code status=0}，而且没有"改回上线"的业务语义
     *       —— 不可逆；</li>
     *   <li>即使不标下架，也只是把"库里已有的正文"换成"一次注定失败的请求"。</li>
     * </ol>
     *
     * <h3>口径</h3>
     * <ul>
     *   <li>{@code updated} —— 真的写进了 {@code jd_text} + {@code jd_source='raw_fallback'}；</li>
     *   <li>{@code skipped} —— 写入 0 行：处理期间别的路径补过了，或这行是 {@code detail}
     *       （质量等级高于本地回退，不许被顶掉，见 {@code backfillJdFromRawById} 的 WHERE）；</li>
     *   <li>{@code failed} —— 这条 raw_text 里取不出<b>能当正文用</b>的内容：标记缺失 / 不像 JD /
     *       不足 {@link #JD_MIN_LENGTH} 字。
     *       <b>不是 notFound</b>：notFound 的含义是"平台说这条岗位没了"，
     *       而这里一条请求都没发，平台什么也没说。3 条 JSON 行的正文分别只有 68/40/78 字，
     *       被 {@code isJdLike} 挡下时记的就是 failed（原因里写清是"正文不足"，不是"岗位没了"）。</li>
     * </ul>
     *
     * <p>{@code detailCalls} 与 {@code searchCalls} <b>恒为 0</b>：本方法不碰 scraper，
     * 也不碰 {@code bossApiClient}。这条断言由单测 T165-1 锁住（verify never）。
     *
     * @param group 已通过幂等闸、且平台无详情端点的目标（非空，调用方判过）
     */
    private void runLocalRawExtraction(List<JdBackfillTarget> group, JdBackfillTaskRegistry.TaskState state) {
        state.setDetailMode(DETAIL_MODE_LOCAL_RAW);
        log.info("[T165] 本批 {} 条 {} 走本地 raw_text 提取（不发平台请求，detailCalls=0）",
                group.size(), platformOf(group.get(0)));

        for (JdBackfillTarget target : group) {
            String rawText;
            try {
                // 一条一次主键查询：这批最多 50 条，全是本机库的毫秒级读。
                // 为什么不批量取：只有这一支需要 raw_text，其他平台取了就是白传（见 Mapper 注释）。
                rawText = jobMapper.selectRawTextById(target.getId());
            } catch (RuntimeException e) {
                // 读库失败是故障，不是"这条没正文" —— 记 failed 并继续下一条，
                // 但**不**中止整批：单条 SQL 出错通常是个例（行被删/连接抖动），
                // 中止会让前面已经写好的 JD 看起来像白写了。
                state.add(JdBackfillResponse.Detail.failed(target.getId(),
                        abbreviate("读取 raw_text 失败：" + e.getMessage(), 200)));
                continue;
            }
            JdPayload jd = jdFromRawText(rawText);
            if (jd.text() == null) {
                // 两种子原因分开写，因为它们的处置完全不同：
                // ① 标记/键都没有 → 这条本来就没存正文，重跑一百次也一样；
                // ② 有正文但不像 JD → 平台给的正文就 40 字，属于数据质量，不是故障。
                String reason;
                if (rawText == null || rawText.isBlank()) {
                    reason = "raw_text 为空，取不出正文（未发任何请求）";
                } else if (rawText.contains(PLATFORM_DESC_MARKER) || rawText.contains("jobDetailData")) {
                    reason = "raw_text 里有报文，但正文不合格（不足 " + JD_MIN_LENGTH
                            + " 字或不像 JD），按规则不拿整条 raw_text 冒充正文（未发任何请求）";
                } else {
                    reason = "raw_text 里没有「" + PLATFORM_DESC_MARKER + "」标记，也没有 "
                            + "jobDetailData.position.desc.description，按规则返回 null"
                            + "（不拿整条 raw_text 冒充正文，未发任何请求）";
                }
                state.add(JdBackfillResponse.Detail.failed(target.getId(), abbreviate(reason, 300)));
                continue;
            }
            // 长度闸：与 applyJd 逐字同一口径（那里是 "length < JD_MIN_LENGTH → failed"）。
            //
            // 为什么必须在这里再判一次，而不是只靠 isJdLike：isJdLike 是"像不像 JD"，
            // 命中关键词（岗位职责/任职要求/工作职责/职位描述）时**不看长度**。
            // 于是"职位描述：兼职，小时工……"这种 62 字的短句会被判合格并写库，
            // 而下一批的取数条件是 CHAR_LENGTH(jd_text) < 80 —— 它又会被选中、又被重写。
            // 实测踩到：id=333 的 62 字正文导致每批都 updated=1，"第二次 updated=0" 永远不成立。
            // 回填的口径是"补一份能当正文用的 JD"，不是"写上任何长度大于 0 的字"。
            if (jd.text().length() < JD_MIN_LENGTH) {
                state.add(JdBackfillResponse.Detail.failed(target.getId(),
                        "正文只有 " + jd.text().length() + " 字（门槛 " + JD_MIN_LENGTH
                                + " 字），不写入；否则它永远不满足'已有 JD'，每批都会被重写一遍（未发任何请求）"));
                continue;
            }
            int rows = jobMapper.backfillJdFromRawById(target.getId(), jd.text(), jd.source(), JD_MIN_LENGTH);
            if (rows == 0) {
                state.add(JdBackfillResponse.Detail.skipped(target.getId(),
                        target.getJdLen() == null ? 0 : target.getJdLen(),
                        "写入 0 行：处理期间该行已被补过 JD，或它已是 detail 正文（本地回退不降级覆盖）"));
                continue;
            }
            log.info("[T165] 岗位 {} 本地提取补 JD 成功：{} 字符，来源 {}",
                    target.getId(), jd.text().length(), jd.source());
            state.add(JdBackfillResponse.Detail.updated(target.getId(), jd.text().length()));
        }
    }

    /**
     * T123：把本批攒下的"已过期"候选一次性落库，并逐条记账。
     *
     * <h3>为什么记账要在写库之后</h3>
     * 明细里的 {@code result=offline} 对调用方意味着"<b>库里那一行已经是 status=0</b>"。
     * 先记账后写库的话，一旦写库失败（或防守 abort），明细就在说谎 ——
     * 而这类"明细说下架了、库里还在招"的不一致，排查起来要对着两张表比，成本极高。
     *
     * <h3>abort 时为什么抛异常</h3>
     * 工单要求"立即停止整批"：防守已经判定"这批的 NOT_FOUND 不可信"，
     * 继续用同一批信号去补 JD 只会重复撞同一面墙。抛出去由 {@code runSafely} 收成
     * {@code aborted}，前端能看到 note 里的原因（而不是一个"跑完了、0 条成功"的假象）。
     * 抛出前先把候选按 {@code notFound} 记账 —— 它们确实没被下架，不能算 offline。
     */
    private void flushOfflineGuard(ExpiredOfflineGuard offlineGuard, JdBackfillTaskRegistry.TaskState state) {
        // 先收尾"有 404 证据但没凑够连续 2 条"的那些：按 notFound 记账，并说明为什么没下架。
        // 不做这一步，它们会既不在 offline 也不在 notFound 里 —— 恒等式一破，
        // 验收时看不出是"少标了"还是"漏算了"。
        offlineGuard.discardWeakCandidates().forEach((id, reason) ->
                state.add(JdBackfillResponse.Detail.notFound(id,
                        abbreviate(reason + "；本批只有这一条连续 NOT_FOUND（门槛是连续 2 条不同 id），"
                                + "未标记下架，下一批还会再遇到它", 300))));
        if (offlineGuard.eligibleCount() <= 0) {
            return;
        }
        ExpiredOfflineGuard.FlushResult result = offlineGuard.flush(probeApi(state), LocalDateTime.now());
        if (result.aborted()) {
            // 一条都不写。候选按 notFound 记账，原因里写清"是防守拦下的"，
            // 免得下一个人以为是采集端报错、跑去查采集端日志。
            Map<Long, String> rest = offlineGuard.discardEligible();
            rest.forEach((id, reason) ->
                    state.add(JdBackfillResponse.Detail.notFound(id,
                            abbreviate(reason + "；但本批对照探测异常，已放弃标记：" + result.abortReason(), 300))));
            log.warn("[T123] 防守生效，本批 {} 条候选一条都没标记：{}", rest.size(), result.abortReason());
            throw new IllegalStateException("T123 防守拦下本批（未标记任何岗位）：" + result.abortReason());
        }
        if (result.markedRows() > 0) {
            result.marked().forEach((id, reason) -> state.add(JdBackfillResponse.Detail.offline(id, reason)));
            // 下架改的是"可见性"：列表、筛选项、推荐池都会因此变化。
            // 与入库成功后 evict+bump 同一份理由，漏掉的后果是"下架了但列表还看得见"。
            jobCache.evictOnJobChange();
            jobCache.bumpPoolVersion();
        }
    }

    /**
     * T123：把守怀里"还没写库"的候选全部按 {@code notFound} 记账（**不写库**）。
     *
     * <p>三种情况会走到这里：
     * <ol>
     *   <li>正常收尾：flush 里已经处理完，这里取到空集合，什么也不做（幂等）；</li>
     *   <li>批次被风控/异常打断：候选一条都不许标，但必须在明细里留痕 —— 否则
     *       "处理了 9 条却只显示 2 条"，管理员会以为没跑到；</li>
     *   <li>防守 abort：{@link #flushOfflineGuard} 里已经记过账，这里是空集合。</li>
     * </ol>
     */
    private void drainGuardAsNotFound(ExpiredOfflineGuard offlineGuard,
                                      JdBackfillTaskRegistry.TaskState state) {
        Map<Long, String> weak = offlineGuard.discardWeakCandidates();
        Map<Long, String> rest = offlineGuard.discardEligible();
        weak.forEach((id, reason) -> state.add(JdBackfillResponse.Detail.notFound(id,
                abbreviate(reason + "；本批未凑成连续 2 条，未标记下架", 300))));
        rest.forEach((id, reason) -> state.add(JdBackfillResponse.Detail.notFound(id,
                abbreviate(reason + "；本批被中断，未标记下架（下一批会重新判定）", 300))));
    }

    /**
     * 对照探测的实现 —— 拿一条"已知活着"的岗位真去打一次详情。
     *
     * <p>这次请求<b>计入</b> {@code detailCalls}（它就是一次真详情），也要走间隔器：
     * 它插在两条待标记之间，如果不等一下，实际间隔就比 3~5s 短，等于自己放松了限流纪律。
     */
    private ExpiredOfflineGuard.Probe probeApi(JdBackfillTaskRegistry.TaskState state) {
        return new ExpiredOfflineGuard.Probe() {
            @Override
            public String pickKnownLive() {
                JdBackfillTarget probe = jobMapper.selectProbeJob(Platforms.LIEPIN, JD_MIN_LENGTH);
                return probe == null ? null : probe.getSourceJobId();
            }

            @Override
            public boolean isAlive(String jobId) {
                // T151：探测的载体仍是猎聘（它的详情最便宜、3~5s 一条），
                // 但"用哪个适配器、等多久、怎么发请求"不再写在编排层。
                PlatformScraper scraper = scraperRegistry.require(Platforms.LIEPIN);
                scraper.pauseBeforeDetail("probe:job=" + jobId);
                state.noteDetailCall(1);
                try {
                    scraper.detail(DetailCommand.of(Platforms.LIEPIN, jobId, null, null));
                    // **判据只有"请求有没有成功"**，不看正文长度。
                    // 对照探测要回答的是"这个平台现在还能不能正常打开详情页"，
                    // 而不是"这条岗位的 JD 够不够 80 字" —— 把正文质量混进来，
                    // 会出现"对照岗位正文太短 → 误判成被封 → 整批不标记"的假阳性。
                    log.info("[T123] 对照探测：job={} 仍可正常打开详情页", jobId);
                    return true;
                } catch (Exception e) {
                    log.warn("[T123] 对照探测失败：job={} -> {}", jobId, e.getMessage());
                    return false;
                }
            }
        };
    }

    /** 这条目标用哪个平台适配器（<b>编排层唯一允许出现的"按平台取东西"</b>）。 */
    private PlatformScraper scraperFor(JdBackfillTarget target) {
        return scraperRegistry.require(platformOf(target));
    }

    /**
     * 这条目标能不能"按库里的 ID 直接取详情"。
     *
     * <p>T151 之前这里写的是 {@code PLATFORM_LIEPIN.equalsIgnoreCase(platformOf(target))} ——
     * 平台名写在编排层，加一个同样"id 就在库里"的平台就得回来改这一行。
     * 现在问的是<b>能力</b>：{@link DetailCapability#BY_PLATFORM_ID} 就是"不用搜索，
     * 按 id 点开"。猎聘有这个能力，智联没有（它连详情端点都没有，采集端会回 501）。
     */
    private boolean isDirectDetailPlatform(JdBackfillTarget target) {
        return scraperFor(target).detailCapability() == DetailCapability.BY_PLATFORM_ID;
    }

    /**
     * T165：这条目标的平台<b>根本没有可用的详情端点</b>（{@link DetailCapability#NONE}，即智联）。
     *
     * <p>判据同样是<b>能力</b>而不是平台名 —— T151 立的规矩，这里照办：
     * 将来再出现一个"检索响应自带正文、没有详情页"的平台，它会自动走进本地提取这条路，
     * 编排层不用再加一行 {@code equals("xxx")}。
     *
     * <p>它决定了 {@link #runLocalRawExtraction}，也就是"这条会不会发出平台请求"：
     * 智联的 {@code /api/c/jobs/{id}/info} 已 404，求职者侧详情还要 {@code x-zp-fe-sign} 签名，
     * 所以对这个平台，<b>任何"去平台上补"的尝试都只有两种结果</b>：
     * 稳定 404（被当成岗位下架，且可能触发不可逆的下架标记），或者一个字都拿不到。
     * 正文本来就在库里的 raw_text 里，没必要出网。
     */
    private boolean hasNoDetailEndpoint(JdBackfillTarget target) {
        return scraperFor(target).detailCapability() == DetailCapability.NONE;
    }

    /**
     * T163：这条目标能不能"凭库里的 {@code security_id} 直接取详情"。
     *
     * <p>两个条件都要满足：
     * <ol>
     *   <li>库里有值 —— 存量行（T163 之前入库的）全是 NULL，它们只能走老路，
     *       等下一次采集被"命中"时补上（见 {@code fillSecurityIdById}）；</li>
     *   <li>这个平台的详情<b>就是按 security_id 换的</b>（{@link DetailCapability#BY_SECURITY_ID}）。
     *       猎聘/智联即便某天被塞了值也不该走这里 —— 它们的详情不认这个键，
     *       走进去就是"拿错键发请求"，而结果只是 notFound（静默失败）。</li>
     * </ol>
     *
     * <p>问能力而不是问平台名：与 T151 的约定一致（{@code DetailCapability} 的类注释）。
     */
    private boolean hasStoredSecurityId(JdBackfillTarget target) {
        if (target.getSecurityId() == null || target.getSecurityId().isBlank()) {
            return false;
        }
        return scraperFor(target).detailCapability() == DetailCapability.BY_SECURITY_ID;
    }

    /**
     * 把库里的这一行包成"取详情"的入参。
     *
     * <p>三个引用键<b>一次传齐</b>，由适配器自己挑用哪个（BOSS 用 security_id、
     * 猎聘用 source_job_id + url、智联没有）。改造前是调用方按平台选传哪个，
     * 那正是平台判断散落在编排层的形态。
     */
    private static DetailCommand detailCommandOf(JdBackfillTarget target, String securityId) {
        DetailCommand cmd = DetailCommand.of(platformOf(target),
                target.getSourceJobId(), target.getSourceUrl(), securityId);
        cmd.setJobId(target.getId());
        return cmd;
    }

    /** 一次定位搜索（带计数，便于核对"每批最多 2 次"）。 */
    private List<BossJobItem> locate(String query, GroupKey key, JdBackfillTaskRegistry.TaskState state) {
        state.noteSearch(query);
        return search(query, key.city(), LOCATE_PAGE_SIZE, false, key.platform());
    }

    /**
     * 拿整页结果去匹配剩余目标。
     *
     * @return 仍然没匹配上的目标（换关键词的输入）
     */
    private List<JdBackfillTarget> collectHits(List<BossJobItem> page,
                                               List<JdBackfillTarget> remaining,
                                               List<Match> out) {
        JdLocateIndex index = JdLocateIndex.of(page);
        List<JdBackfillTarget> unmatched = new ArrayList<>();
        for (JdBackfillTarget target : remaining) {
            JdLocateIndex.Located located = index.find(target.getSourceUrl());
            if (located == null) {
                unmatched.add(target);
            } else {
                out.add(new Match(target, located));
            }
        }
        return unmatched;
    }

    /**
     * 取详情并落库。
     *
     * <p>两条路径，按<b>采集端有没有 /api/jobs/detail</b> 自动选：
     * <ul>
     *   <li>{@code per_id}：只给目标各打一次详情（T113 的目标路径）；</li>
     *   <li>{@code batch_prefix}：采集端没升级时的降级路径，按"前 N 条"取，
     *       会为夹在中间的无关岗位陪跑 —— 功能不退，只是慢。</li>
     * </ul>
     * 非 BOSS 来源（智联自带正文）<b>一条详情都不打</b>。
     *
     * <p>T120 起猎聘<b>不会出现在这里</b> —— 它在 {@code runBatch} 里就被分流到
     * {@link #runDirectDetails} 了（按库里的 job_id 直取，不搜索）。这个方法留在
     * "走到这里说明已经搜过了"的语义上。
     *
     * <p>T165 起连智联也不该出现在这里了（{@link #hasNoDetailEndpoint} 那一支会先把它分走，
     * 一条搜索都不发）。下面的 {@code NONE} 分支因此变成**防御性兜底**：留着是为了
     * "分流条件哪天被改坏时，智联不至于掉进重搜 + 详情"，而不是因为它还有正路可走。
     */
    private void applyForQuery(GroupKey key, String query, List<Match> matches,
                               JdBackfillTaskRegistry.TaskState state) {
        if (matches.isEmpty()) {
            return;
        }
        // T151：分支依据从"平台名是不是 boss"改成"这个平台有没有详情能力"。
        // 语义与改造前一一对应：NONE = 检索响应自带正文（智联）；
        // BY_SECURITY_ID = 必须先搜索才能拿到引用键（BOSS）；
        // 剩下的（理论上到不了的 BY_PLATFORM_ID）与改造前的 else 一样走前缀降级。
        PlatformScraper scraper = scraperRegistry.require(key.platform());
        DetailCapability capability = scraper.detailCapability();
        if (capability == DetailCapability.NONE) {
            state.setDetailMode(DETAIL_MODE_NONE);
            for (Match match : matches) {
                state.add(applyJd(match.target(), match.located().item()));
            }
            return;
        }
        if (capability == DetailCapability.BY_SECURITY_ID && scraper.supportsPerIdDetail()) {
            state.setDetailMode(DETAIL_MODE_PER_ID);
            applyPerId(scraper, matches, state);
        } else {
            state.setDetailMode(DETAIL_MODE_PREFIX);
            applyByPrefix(key, query, matches, state);
        }
    }

    /**
     * 目标路径：按 {@code security_id} 逐条取详情，<b>中间不夹无关岗位</b>。
     *
     * <p>间隔由 {@link DetailPacer} 负责，且只在"真的要发下一次详情"之前等 ——
     * 目标没有 security_id 被跳过时不算一次请求，也就不该产生一次等待。
     */
    private void applyPerId(PlatformScraper scraper, List<Match> matches,
                            JdBackfillTaskRegistry.TaskState state) {
        int calls = 0;
        for (Match match : matches) {
            Long jobId = match.target().getId();
            String securityId = match.located().item().getSecurityId();
            if (securityId == null || securityId.isBlank()) {
                state.add(JdBackfillResponse.Detail.failed(jobId,
                        "列表未返回 security_id，无法取详情（该条只能等下次采集）"));
                continue;
            }
            if (calls > 0) {
                scraper.pauseBeforeDetail("detail:job=" + jobId);
            }
            calls++;
            state.noteDetailCall(1);
            try {
                Optional<PlatformJobItem> got = scraper.detail(detailCommandOf(match.target(), securityId));
                if (got.isEmpty()) {
                    state.add(JdBackfillResponse.Detail.failed(jobId,
                            "平台适配器未返回详情（platform=" + scraper.platform() + "，未写入任何数据）"));
                    continue;
                }
                state.add(applyJd(match.target(), got.get().toBossJobItem()));
            } catch (Exception e) {
                if (isRiskControl(e)) {
                    // 风控之下继续发请求只会加重封禁（铁律：已封禁状态不再请求）。
                    // 记下这一条，然后把整批中止 —— 由 runSafely 收成 aborted。
                    state.add(JdBackfillResponse.Detail.failed(jobId,
                            abbreviate("采集端风控，已停止本批：" + e.getMessage(), 200)));
                    throw new IllegalStateException("采集端风控（已停止本批，未继续请求）：" + e.getMessage(), e);
                }
                state.add(JdBackfillResponse.Detail.failed(jobId,
                        abbreviate("详情请求失败：" + e.getMessage(), 200)));
            }
        }
    }

    /**
     * 降级路径：用同一个 query 再搜一次，<b>开 with_detail 取前 N 条</b>。
     *
     * <p>N = 目标在页里最靠后的位置 + 1（封顶 {@link #MAX_DETAIL_PREFIX_FALLBACK}）。
     * 位置超出预算的目标不再进详情轮，直接记 failed 并说明"是预算不够，不是岗位没了"。
     */
    private void applyByPrefix(GroupKey key, String query, List<Match> matches,
                               JdBackfillTaskRegistry.TaskState state) {
        List<Match> withinBudget = new ArrayList<>();
        int maxPosition = -1;
        for (Match match : matches) {
            if (match.located().position() >= MAX_DETAIL_PREFIX_FALLBACK) {
                state.add(JdBackfillResponse.Detail.failed(match.target().getId(),
                        "目标排在搜索结果第 " + (match.located().position() + 1)
                                + " 位，超出本批详情预算 " + MAX_DETAIL_PREFIX_FALLBACK
                                + "（采集端不支持按 id 取详情，升级采集端后无此限制）"));
                continue;
            }
            withinBudget.add(match);
            maxPosition = Math.max(maxPosition, match.located().position());
        }
        if (withinBudget.isEmpty()) {
            return;
        }

        int need = maxPosition + 1;
        state.noteDetailCall(need);
        List<BossJobItem> detailed = search(query, key.city(), need, true, key.platform());
        JdLocateIndex index = JdLocateIndex.of(detailed);
        for (Match match : withinBudget) {
            JdLocateIndex.Located again = index.find(match.target().getSourceUrl());
            if (again == null) {
                // 两次请求之间列表顺序漂移，目标滑出了前 N 条 —— 不写库，交给下一次。
                state.add(JdBackfillResponse.Detail.failed(match.target().getId(),
                        "详情轮重搜后未再命中该岗位（列表顺序在两次请求之间漂移），本次跳过"));
                continue;
            }
            state.add(applyJd(match.target(), again.item()));
        }
    }

    /**
     * 把采集端这条的正文写进库（<b>只写 jd 两列</b>，按 id 定位）。
     *
     * <p>UPDATE 返回 0 行不是失败：说明这行在我们处理期间已经被补过 JD
     * （SQL 的 WHERE 里带着"现有 JD 必须短于阈值"）。幂等语义下这种情况记 skipped，
     * 记 failed 会让人以为要重跑，而重跑一次的结果还是一样。
     */
    private JdBackfillResponse.Detail applyJd(JdBackfillTarget target, BossJobItem item) {
        JdPayload jd = resolveJdText(item);
        if (jd.text() == null || jd.text().length() < JD_MIN_LENGTH) {
            return JdBackfillResponse.Detail.failed(target.getId(), "采集端这条没给出合格正文（"
                    + (jd.text() == null ? "空" : jd.text().length() + " 字符") + "）");
        }
        int rows = jobMapper.backfillJdById(target.getId(), jd.text(), jd.source(), JD_MIN_LENGTH);
        if (rows == 0) {
            return JdBackfillResponse.Detail.skipped(target.getId(),
                    target.getJdLen() == null ? 0 : target.getJdLen(),
                    "写入 0 行：处理期间该行已被补过 JD（不覆盖）");
        }
        log.info("[T113] 岗位 {} 补 JD 成功：{} 字符，来源 {}", target.getId(), jd.text().length(), jd.source());
        return JdBackfillResponse.Detail.updated(target.getId(), jd.text().length());
    }

    // ---------- 选词与工具 ----------

    /**
     * 出现次数最多的标题（并列取先出现的）。
     *
     * <p>为什么取"最多"而不是"第一条"：一批 5 条里 3 条都是 {@code Java开发工程师} 时，
     * 用这个关键词能<b>一次覆盖 3 条</b>；若用第一条恰好是那个孤例，后面几条全落空。
     * 这不是优化，是"一页覆盖多个目标"能不能成立的前提。
     */
    private static String dominantTitle(List<JdBackfillTarget> targets) {
        return dominant(targets, JdBackfillTarget::getTitle);
    }

    /**
     * T139：把"出现最多的标题"清洗成**能搜的词**，而不是把整条标题当查询词。
     *
     * <p>实测踩到的坑（2026-10-27）：BOSS 待补 JD 的标题长这样 ——
     * {@code 10-15k全栈开发工程师Java + Vue /电商方向}、
     * {@code Java/C/C++/Python/前端/测试（0经验可投）}。
     * 原实现直接把整串丢给搜索，命中率自然极低（一次搜索只有 15 条结果，
     * 长尾查询几乎不可能把目标岗位排进来），表现为 {@code notFound=N / detailCalls=0}。
     *
     * <p>清洗复用 {@code RefreshKeywordExtractor}：它本来就是为"从标题抽查询词"写的
     * （已知岗位名清单 → 最长 token，且过滤 急招/应届/外包 这类噪声）。
     * 抽不出来时**退回原标题**，不因为清洗失败就把这条批次做废。
     */
    private static String titleQueryOf(JdBackfillTarget target) {
        return cleanQuery(target.getTitle());
    }

    /** 单条标题清洗；空/抽不出时返回原值（可能为 null，交给上层判空）。 */
    private static String cleanQuery(String title) {
        if (title == null || title.isBlank()) {
            return title;
        }
        try {
            String keyword = RefreshKeywordExtractor.extract(title).getValue();
            return (keyword == null || keyword.isBlank()) ? title : keyword;
        } catch (RuntimeException e) {
            // 抽取器承诺"任何输入都不抛异常"，这里再兜一层：清洗只是优化，不该让整批失败
            return title;
        }
    }

    /** 出现次数最多的公司名；全部为空时返回 null（那就只用标题搜一次）。 */
    private static String dominantCompanyName(List<JdBackfillTarget> targets) {
        return dominant(targets, JdBackfillTarget::getCompanyName);
    }

    /**
     * T139：先按条清洗标题，再取出现次数最多的那个清洗词。
     *
     * <p>顺序很关键：**先清洗再取众数**。反过来（先取众数再清洗）会把
     * "同类岗位但标题写法不同"的情况判成不同关键词，清洗的意义就没了。
     */
    private static String dominantCleanedTitle(List<JdBackfillTarget> targets) {
        return dominant(targets, t -> cleanQuery(t.getTitle()));
    }

    private static String dominant(List<JdBackfillTarget> targets,
                                   Function<JdBackfillTarget, String> getter) {
        Map<String, Integer> freq = new LinkedHashMap<>();
        for (JdBackfillTarget target : targets) {
            String value = getter.apply(target);
            if (value == null || value.isBlank()) {
                continue;
            }
            freq.merge(value.trim(), 1, Integer::sum);
        }
        String best = null;
        int bestCount = 0;
        for (Map.Entry<String, Integer> entry : freq.entrySet()) {
            // 严格大于：并列时保留先出现的那个，保证同一批的搜索关键词稳定可复跑。
            if (entry.getValue() > bestCount) {
                best = entry.getKey();
                bestCount = entry.getValue();
            }
        }
        return best;
    }

    private static String platformOf(JdBackfillTarget target) {
        return (target.getSource() == null || target.getSource().isBlank())
                ? Platforms.BOSS : target.getSource().trim();
    }

    /**
     * 调采集端搜索（薄封装，只为统一日志与参数默认值）。
     *
     * <p>{@code detailDelayMin/Max} <b>故意不传</b>：采集端默认已是 15~25s
     * （T109 的实测结论：4~6s 下第 15 条就吃软限流）。在这里写死一份，等采集端
     * 再调优时就会变成"两边不一致"，而且没人会记得回来改这里。
     */
    private List<BossJobItem> search(String query, String city, int count,
                                     boolean withDetail, String platform) {
        IngestRequest req = new IngestRequest();
        req.setQuery(query);
        req.setCity(city);
        req.setPages(1);
        req.setCount(count);
        req.setWithDetail(withDetail);
        req.setPlatform(platform);

        long startedAt = System.currentTimeMillis();
        List<BossJobItem> items = bossApiClient.search(req, platform);
        log.info("[T113] 搜索 query={} city={} count={} withDetail={} platform={} -> {} 条，耗时 {}ms",
                query, city, count, withDetail, platform, items.size(),
                System.currentTimeMillis() - startedAt);
        return items;
    }

    /** {@code job.city} 可能是"广州黄埔区"，采集端的 city 参数只认一级城市。 */
    private static String cityOf(String rawCity) {
        CityCatalog.Split split = CityCatalog.split(rawCity);
        return split == null ? null : split.city();
    }

    /**
     * 这个异常是不是"账号已经被风控 / 平台已经在限流"。
     *
     * <p><b>T151 起判据搬到了 {@link PlatformFailures}</b>：它是"失败两级语义"的唯一实现
     * （整站失败 → 停整批；单条跳过 → 继续下一条），平台适配层与编排层共用一份。
     * 这里保留同名方法只为不改动下面十几处调用点的可读性 —— 语义<b>逐字未变</b>。
     */
    private static boolean isRiskControl(Exception e) {
        return PlatformFailures.isWholeSite(e);
    }

    /**
     * 这个异常是不是"平台上这条岗位已经没了"（T120）。
     *
     * <p>判它、并记 {@code notFound} 而不是 {@code failed}，与 T113 的口径一致：
     * 岗位下架是数据自然损耗，不是系统故障。判据见 {@link PlatformFailures#isJobGone(Throwable)}。
     */
    private static boolean isJobGone(Exception e) {
        return PlatformFailures.isJobGone(e);
    }

    /**
     * T123：这条失败<b>够不够格</b>去改 {@code job.status}（两种硬证据：404 / job-expired 模板）。
     * 判据见 {@link PlatformFailures#isExpiredEvidence(Throwable)}。
     */
    private static boolean isExpiredEvidence(Exception e) {
        return PlatformFailures.isExpiredEvidence(e);
    }

    /** 把"凭哪条证据判的"拼成人话。见 {@link PlatformFailures#evidenceOf(Throwable)}。 */
    private static String evidenceOf(Exception e) {
        return PlatformFailures.evidenceOf(e);
    }

    private String abbreviate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength) + "...";
    }

    /** 分组键：搜索请求必须带平台与一级城市，两者都不同就是两次独立的搜索。 */
    private record GroupKey(String platform, String city) {
    }

    /** 一条"库里目标 ↔ 搜索结果"的配对。 */
    private record Match(JdBackfillTarget target, JdLocateIndex.Located located) {
    }

    /**
     * 选本次要处理的岗位。
     *
     * <p>{@code jobIds} 优先于 {@code source/limit}：运维点名要补哪几条时，
     * 不该被抽样顺序或 limit 截断影响（T113 保留这个入口不变）。
     */
    private List<JdBackfillTarget> resolveBackfillTargets(JdBackfillRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }

        if (request.getJobIds() != null && !request.getJobIds().isEmpty()) {
            List<Long> ids = request.getJobIds().stream()
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
            if (ids.isEmpty()) {
                throw new IllegalArgumentException("jobIds 里没有有效 id");
            }
            return jobMapper.selectJdBackfillByIds(ids);
        }

        String source = request.getSource() == null ? "" : request.getSource().trim();
        if (source.isEmpty()) {
            throw new IllegalArgumentException("jobIds 与 source 至少给一个");
        }

        int limit = request.getLimit() == null ? DEFAULT_BACKFILL_LIMIT : request.getLimit();
        if (limit <= 0) {
            throw new IllegalArgumentException("limit 必须大于 0");
        }
        if (limit > MAX_BACKFILL_LIMIT) {
            limit = MAX_BACKFILL_LIMIT;
        }
        // 默认 true：这个接口的默认用途是"补没有的"，不是"重写所有的"。
        boolean onlyMissing = request.getOnlyMissing() == null || Boolean.TRUE.equals(request.getOnlyMissing());
        return jobMapper.selectJdBackfillBySource(source, onlyMissing, JD_MIN_LENGTH, limit);
    }
}
