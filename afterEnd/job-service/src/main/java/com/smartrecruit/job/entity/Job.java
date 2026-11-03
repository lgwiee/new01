package com.smartrecruit.job.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.smartrecruit.job.credibility.CredibilitySignal;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
@TableName("job")
public class Job {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("source")
    private String source;

    @TableField("source_url")
    private String sourceUrl;

    /**
     * <b>平台岗位 ID</b>（T116）：从 {@code source_url} 抽出来的岗位主键，
     * 例如 BOSS 的 {@code 89e17adbf5f5281d0nF82tm_ElFS}、猎聘的 {@code 1985753371}、
     * 智联的 {@code CC462765780J40883164313}。
     *
     * <p><b>为什么需要它</b>：{@code source_url} 会漂（带 {@code ?ka=search_list_1}、
     * 翻页/渠道参数、{@code http}/{@code https}），而岗位 ID 不会。入库判重从
     * "URL 的 md5" 换成 {@code (source, source_job_id)} 之后，同一个岗位换个 URL
     * 进来不会再被插一条新行。
     *
     * <p><b>可以为 NULL</b>：抽不出 ID 的来源（未适配的平台、URL 形态变了）保持 NULL，
     * 判重退回 {@code spider_log} 的 url hash。MySQL 唯一索引对 NULL 天然放行，
     * 所以 {@code uk_source_jobid} 不会挡住这些行。
     *
     * <p>对应列 {@code varchar(64)} + 索引 {@code idx_source_job(source, source_job_id)}，
     * 见 {@code afterEnd/sql/t116_job_source_id.sql}。
     */
    @TableField("source_job_id")
    private String sourceJobId;

    /**
     * <b>BOSS 的加密岗位引用</b>（T163）—— 采集端的 {@code security_id}，
     * <b>不是</b> {@code source_url} 里那串 job_id（见 {@code api_server.py:181}）。
     *
     * <h3>为什么要单独存一列</h3>
     * 它是 BOSS 详情接口唯一认的引用键。T163 之前它只存在于<b>搜索结果</b>里，
     * 所以补 JD 必须先"按标题/公司重搜 → 在结果里找到这一条 → 取它的 security_id"，
     * 命中率被"平台还搜不搜得到"卡死 —— 实测三批 updated 4/1/0、notFound 15/18/19，
     * 约 13%。存下来之后，有这一行的目标可以直接 {@code fetchDetail}，不再发搜索。
     *
     * <h3>长度：实测 224~332，列是 varchar(512)</h3>
     * 工单原写"约 200 字符 / varchar(255)"，实测（采集端本地缓存 270 条 search item）
     * min 224 / 中位 328 / max 332，<b>90.4% 超过 255</b> —— 本机 sql_mode 是
     * {@code STRICT_TRANS_TABLES}，255 会让九成的 boss 行入库直接 1406。
     * 所以列定 512（见 {@code afterEnd/sql/t163_job_security_id.sql} 的文件头）。
     *
     * <p><b>超长（>512）一律写 NULL + WARN，绝不截断</b>：截断得到的是"看起来对但错"的键，
     * 拿它调详情可能拉到别的岗位、也可能 404 —— 而后者的现象与"岗位真的没了"一模一样，
     * 会把 notFound 这个用来衡量收益的口径污染掉。判定在
     * {@code JobIngestServiceImpl#securityIdOf}。
     *
     * <h3>为什么只有 boss 有值</h3>
     * 猎聘/智联的检索响应里根本没有这个字段。它们的行保持 {@code NULL} ——
     * <b>绝不允许</b>拿 {@code source_job_id} 或 URL 里那串 id 兜底填进来：
     * 采集端的详情接口只认 security_id，塞错的值会让"直连"全部失败，
     * 而且是静默失败（看起来像"岗位没了"）。
     *
     * <h3>为什么既不进 {@code jobListColumns}、也不进详情 VO</h3>
     * 它不是展示字段，是补 JD 的执行参数（DSH 2026-11-03 明确：两处都不要带）。
     * 一页 20 条 × 平均 328 字符 ≈ 6.5KB 的白传，且对前端零价值（T91/T92 瘦身口径）。
     * 只有<b>按 id 取单条</b>（MyBatis-Plus 的 {@code selectById}，按本实体的注解列清单
     * 生成 SQL）与<b>回填目标查询</b>（{@code selectJdBackfillBySource/ByIds}）需要它。
     *
     * <p>列定义见 {@code afterEnd/sql/t163_job_security_id.sql}（varchar(512) NULL，不建索引）。
     */
    @TableField("security_id")
    private String securityId;

    @TableField("title")
    private String title;

    @TableField("company_name")
    private String companyName;

    @TableField("city")
    private String city;

    @TableField("salary_range")
    private String salaryRange;

    // ==================== T149：薪资结构化三列 ====================
    // 三列都是 salary_range 的**派生值**，入库时由 SalaryParser 算好写进去
    // （不是查询时现算）。原文 salary_range 永远是唯一真相，三列可以随时整列重算。
    //
    // 为什么加列而不是继续在 SQL 里 REGEXP：见 JobMapper.xml 里 T149 的注释与
    // afterEnd/sql/t149_salary_struct.sql 的文件头。一句话 —— 字符串解析不该住在 WHERE 里。

    /**
     * 薪资下限，单位 <b>K（千元）</b>；时间基看 {@link #salaryInterval}。
     *
     * <p>NULL 表示<b>面议 / 空串 / 解析失败</b>，<b>不是 0</b>：
     * 0 会被读成"真实 0 薪"，而且会让"5K以下"这一档混进一堆面议岗位。
     *
     * <p>T160：列的精度是 <b>DECIMAL(12,3)</b>（原 10,2）。2 位装不下小额时薪 ——
     * {@code 15.5元/时} = 0.0155，存成 0.02 误差 29%。Java 侧由
     * {@code SalaryParser} 先收敛到 3 位，两侧永远同一精度。
     */
    @TableField("salary_min_k")
    private BigDecimal salaryMinK;

    /** 薪资上限，单位同上。单值写法（如 {@code 200元/天}）时与 {@link #salaryMinK} 相同。 */
    @TableField("salary_max_k")
    private BigDecimal salaryMaxK;

    /**
     * 时间基：{@code monthly} / {@code daily} / {@code hourly} / {@code yearly}，NULL 同上。
     *
     * <p>它的存在是为了<b>不折算</b>：{@code 200-300元/天} 存 0.200/0.300 + {@code daily}，
     * 而不是乘 22 天变成 4.4/6.6K 月薪 —— 乘数是一个没人能长期担保的假设。
     */
    @TableField("salary_interval")
    private String salaryInterval;

    @TableField("experience_required")
    private String experienceRequired;

    @TableField("education_required")
    private String educationRequired;

    /**
     * 行业（如 互联网 / 电子商务）。
     *
     * <p><b>这是数据缺口，不是代码缺口</b>：采集端当初只抓了 title/company/city/salary/
     * 经验/学历，没有抓行业，所以现有 43 条岗位这一列全是 NULL。
     * 列先建好，等采集端入库时开始填值（并重新采集）之后，筛选自然就有数据了。
     * 在那之前**不要给这个字段编造任何默认值** —— 假的行业会让筛选结果变得不可信。
     */
    @TableField("industry")
    private String industry;

    /**
     * 公司规模（BOSS 的取值形如 0-20人 / 100-499人 / 1000-9999人）。
     * 同 {@link #industry}：列已就位，数据待重新采集。
     */
    @TableField("company_scale")
    private String companyScale;

    @TableField("welfare")
    private String welfare;

    /**
     * <b>结构化标签串</b>：`行业：…；规模：…；融资阶段：…；招聘者：…；职位：…；技能：…`。
     *
     * <p>它由 {@code JobIngestServiceImpl#buildDescription} 按采集字段拼出来，
     * T19 的 {@code JobDescriptionParser} / {@code EmployerTypeClassifier} 靠它解析
     * 融资阶段与招聘方身份。<b>不要往里塞 JD 正文</b> —— 那是 {@link #jdText}。
     *
     * <p>T103 之前这里被 T100 塞过一次 JD（`raw_text.jd` 回填），后果是
     * "详情页的职位描述其实是标签串"与"数据质量把长标签串算成有 JD"两个问题同时存在。
     * T103 起分工固定：本列只放标签串，JD 正文一律进 {@link #jdText}。
     */
    @TableField("description")
    private String description;

    /**
     * <b>JD 正文</b>（岗位职责 / 任职要求原文）。T103 新增。
     *
     * <p>为什么单独一列而不是复用 description：
     * <ol>
     *   <li>数据质量面板要回答"有多少条岗位真的有 JD"，而标签串长度也能超过 80 ——
     *       同列存储让这个口径永远算不准（修前实测 boss 121 条、zhilian 56 条长标签串被误计）；</li>
     *   <li>详情页"职位描述"要显示给人看，标签串给用户看等于没写；</li>
     *   <li>T19 的解析输入必须是标签串，混进 JD 正文会改变等级判定（静默错误）。</li>
     * </ol>
     *
     * <p>列类型 MEDIUMTEXT：实测最长 JD 4551 字符，TEXT 的 64KB 上限迟早不够。
     */
    @TableField("jd_text")
    private String jdText;

    /**
     * JD 来源：{@code detail} / {@code detail_list} / {@code manual} / {@code raw_fallback}。
     *
     * <p>必须留着这一列，否则回填出错时无法回答"这条正文是从哪来的"：
     * {@code raw_fallback} = 从 {@code raw_text.jd} 里挖出来的（存量回填与新采集的兜底），
     * {@code detail} = 采集端明确给的 JD 字段，{@code manual} = 用户投稿填的。
     */
    @TableField("jd_source")
    private String jdSource;

    @TableField("raw_text")
    private String rawText;

    @TableField("status")
    private Integer status;

    // ==================== T102：下架闭环 ====================

    /**
     * 最近一次被<b>成功看到</b>的时间（不是采集时间）。
     *
     * <p>两个写入点：① 采集入库时"它出现在列表里"；② 采集器上报"详情页还在"。
     * 它是每日扫描判"7 天没出现"的唯一依据 —— 用 {@code created_at} 会永远不满足条件，
     * 用 {@code updated_at} 则会被任何一次无关的写库刷新（S6 事故就是栽在这上面）。
     */
    @TableField("last_seen_at")
    private LocalDateTime lastSeenAt;

    /**
     * 连续未命中次数：详情 404 / 页面提示"已下线" 时 +1，成功看到时清零。
     *
     * <p>做成计数而不是"见到 404 就下架"，是因为单次 404 很可能是平台抽风或网络抖动；
     * 连中三次才判定，是"宁可晚一点下架，也别误杀在招岗位"。
     */
    @TableField("miss_count")
    private Integer missCount;

    /** 下架时间；NULL = 在招（或"用户投稿待审"这种从未上线过的状态）。 */
    @TableField("offline_at")
    private LocalDateTime offlineAt;

    /**
     * 下架原因。取值：{@code detail_404} / {@code not_in_list_7d} / {@code manual} /
     * {@code user_report} / <b>{@code job_expired}</b>（T123：补 JD 时详情页 404，
     * 经"连续 2 条 + 对照探测"两道闸确认后下架）。
     *
     * <p>为什么 T123 不沿用 {@code detail_404}：那个值来自 T102 的"每日扫描 + 用户标注"，
     * 判定依据是"我们打不开"；{@code job_expired} 的依据是"采集端拿到了 404 页面 +
     * 对照探测证明我们没被封"。两者若混成一个值，将来想说清
     * "到底有多少条是采集侧确认过期的"就再也分不出来了。
     *
     * <p><b>不允许静默置 0</b>：任何由系统下架的行都必须写原因，否则运营看到一条
     * "已下架但不知道为什么"的岗位，只能去翻日志。历史例外是 T78 的用户投稿待审
     * （status=0 但从没上过线），它们的 reason 为 NULL，前端用 source 区分。
     */
    @TableField("offline_reason")
    private String offlineReason;

    @TableField("published_at")
    private LocalDateTime publishedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;

    // ==================== T19：计算字段（不落库） ====================
    // 以下字段全部 exist=false：它们由 JobServiceImpl 在**读出来之后**按规则算出来，
    // 不是表里的数据。T19 铁律 5 明确要求"不改表结构、不改动既有数据行"，
    // 所以这里只能用非持久化字段，绝不能加列。
    //
    // 为什么放在 Job 实体而不是另建 VO：/api/job/list 返回的就是 IPage<Job>，
    // 前端卡片要显示身份标签与 L? 徽标；另建 VO 意味着要么改返回类型（破坏 T17 复验），
    // 要么再包一层 DTO 做字段拷贝（239 行数据的无谓转换）。

    /**
     * 招聘方身份：DIRECT / HEADHUNTER / STAFFING / OUTSOURCING / UNKNOWN。
     * 由 {@code EmployerTypeClassifier} 计算，见 T19 需求书 §2。
     */
    @TableField(exist = false)
    private String employerType;

    /** 招聘方身份的中文标签，如 猎头代招。前端直接渲染这个值。 */
    @TableField(exist = false)
    private String employerTypeLabel;

    /**
     * 岗位可信度等级 L1–L5。
     *
     * <p>T92 之前它由 {@code CredibilityEvaluator} 每次请求现算（{@code exist=false}）；
     * 现在落成真实列 {@code job.credibility_level}，入库/回填时算好写进去，
     * 列表与统计<b>直接读</b>。
     *
     * <p><b>仍然是"缓存值"而不是"事实值"</b>：工商核验结论会变（T29），
     * 所以读取时要拿 {@link #credibilityComputedAt} 跟核验缓存的时刻比对，
     * 过期就重算（见 {@code CredibilityPersistenceService}）。
     * 值为 NULL 表示"还没算过"，同样回退到实时计算 —— 所以加列不影响任何老数据。
     */
    @TableField("credibility_level")
    private String credibilityLevel;

    /** 可信度内部排序分（0–100），仅用于同等级内排序与调试，不对外单独解释。 */
    @TableField(exist = false)
    private Integer credibilityScore;

    /**
     * T92：命中信号清单的<b>库内原文</b>（{@code job.credibility_signals}，JSON 列）。
     *
     * <p>用 String 接而不是直接映射成对象：JSON 列在 MySQL 侧是文本协议，
     * 交给 {@code CredibilityPersistenceService} 统一反序列化，
     * 解析失败可以按"没算过"处理，不会让一次坏数据炸掉整个列表。
     */
    @TableField("credibility_signals")
    private String credibilitySignalsJson;

    /**
     * T92：反序列化后的信号清单（非持久化，读库后填充）。
     *
     * <p>与 {@link #credibilitySignalsJson} 分开存，是为了让"统计信号命中数"
     * 不必对同一份 JSON 反复解析；它只在内存中流转，不写回表。
     */
    @TableField(exist = false)
    private List<CredibilitySignal> credibilitySignals;

    /**
     * T92：本行 {@code level / signals} 的计算时刻（{@code job.credibility_computed_at}）。
     *
     * <p>它存在的唯一理由是回答"这份缓存是不是核验之前算的"。
     * 没有它，用户在管理端点了一次工商核验，库里的等级会一直停在旧值 ——
     * 而且不会报错，只会安静地错下去。
     */
    @TableField("credibility_computed_at")
    private LocalDateTime credibilityComputedAt;

    // ==================== T23/P0：数据新鲜度（计算字段，不落库） ====================
    // 与上面同样用 exist=false，理由一致：不改表结构。
    // 只放这两个计算值，不放 createdAt/updatedAt —— 那两个是表里真实存在的列，
    // MyBatis 已经能查出来，再声明一遍反而容易和实际列漂移。

    /**
     * 距<b>采集时间</b>（{@code created_at}）的整天数。
     * 由 {@code FreshnessUtils.daysSinceCollected} 计算 —— T43 起不再看 {@code updatedAt}。
     * 采集时间为空时为 null（<b>不填 0</b>，也<b>不拿 updatedAt 顶替</b> —— 见 FreshnessUtils 的说明）。
     */
    @TableField(exist = false)
    private Integer freshnessDays;

    /** 新鲜度档位：FRESH / AGING / STALE / VERY_STALE / UNKNOWN */
    @TableField(exist = false)
    private String freshnessLevel;

    // ==================== T107：用户标注数（计算字段，不落库） ====================
    // 与上面同样用 exist=false：标注数住在 job_offline_report 里，
    // 它是一条**派生统计**，不是 job 行的属性。为了"列表能显示标注数"而给 job 加列，
    // 就要在每个标注/核实动作里维护计数 —— 那是一份必然和明细对不上的冗余。

    /**
     * 该岗位被用户标注的总次数（所有状态都算）。
     *
     * <p>只在**管理端列表**填充（{@code JobServiceImpl#applyReportCounts}），
     * 求职端列表不查它 —— 求职者不需要知道"多少人报过这条岗位下架"，
     * 而且那会让列表多一次聚合查询。
     */
    @TableField(exist = false)
    private Integer reportCount;

    /** 该岗位当前还有几条待核实（管理端列表用；0 表示队列里没有它的待办）。 */
    @TableField(exist = false)
    private Integer pendingReportCount;
}