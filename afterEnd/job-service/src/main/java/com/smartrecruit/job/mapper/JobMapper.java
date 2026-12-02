package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.job.dto.JdBackfillTarget;
import com.smartrecruit.job.entity.Job;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
public interface JobMapper extends BaseMapper<Job> {

    IPage<Job> searchJobs(Page<Job> page,
                          @Param("keyword") String keyword,
                          @Param("city") String city,
                          @Param("district") String district,
                          @Param("experience") String experience,
                          @Param("salary") String salary,
                          @Param("education") String education,
                          @Param("industry") String industry,
                          @Param("companyScale") String companyScale,
                          @Param("source") String source,
                          @Param("credibilityLevel") String credibilityLevel,
                          @Param("filterByCredibilityLevel") boolean filterByCredibilityLevel,
                          @Param("salaryNumeric") boolean salaryNumeric,
                          @Param("salaryOverlap") boolean salaryOverlap,
                          @Param("provinceCities") List<String> provinceCities,
                          @Param("publishedWithinDays") Integer publishedWithinDays,
                          @Param("keywordScope") String keywordScope,
                          @Param("onlyTitleMatch") Boolean onlyTitleMatch);

    /**
     * T95 任务2：与 {@link #searchJobs} 同条件（复用同一个 {@code <sql>} 片段）的 COUNT(*)，
     * 单独拆出来是为了把"count 耗时"从"主查询耗时"里分离，便于定位小页固定开销。
     *
     * @return 在招岗位总数（status=1 + 各筛选条件）
     */
    long countSearchJobs(@Param("keyword") String keyword,
                         @Param("city") String city,
                         @Param("district") String district,
                         @Param("experience") String experience,
                         @Param("salary") String salary,
                         @Param("education") String education,
                         @Param("industry") String industry,
                         @Param("companyScale") String companyScale,
                         @Param("source") String source,
                         @Param("credibilityLevel") String credibilityLevel,
                         @Param("filterByCredibilityLevel") boolean filterByCredibilityLevel,
                         @Param("salaryNumeric") boolean salaryNumeric,
                         @Param("salaryOverlap") boolean salaryOverlap,
                         @Param("provinceCities") List<String> provinceCities,
                         @Param("publishedWithinDays") Integer publishedWithinDays,
                         @Param("keywordScope") String keywordScope,
                         @Param("onlyTitleMatch") Boolean onlyTitleMatch);

    /**
     * T201：相关性统计（行口径）。复用同一个 {@code jobMatchConditions}，
     * 一次给出 {@code allRows}（命中行数）与 {@code titleHits}（其中标题命中的行数）。
     *
     * <p>keyword 为空时调用方不会调它（无关键词不做相关性判定）。
     * 表不存在 / SQL 异常由调用方 try/catch 降级成 0 —— 统计是展示层配角，
     * 不能让它把整个列表接口带挂。
     */
    Map<String, Object> countRelevanceBreakdown(
            @Param("keyword") String keyword,
            @Param("city") String city,
            @Param("district") String district,
            @Param("experience") String experience,
            @Param("salary") String salary,
            @Param("education") String education,
            @Param("industry") String industry,
            @Param("companyScale") String companyScale,
            @Param("source") String source,
            @Param("credibilityLevel") String credibilityLevel,
            @Param("filterByCredibilityLevel") boolean filterByCredibilityLevel,
            @Param("salaryNumeric") boolean salaryNumeric,
            @Param("salaryOverlap") boolean salaryOverlap,
            @Param("provinceCities") List<String> provinceCities,
            @Param("publishedWithinDays") Integer publishedWithinDays,
            @Param("keywordScope") String keywordScope,
            @Param("onlyTitleMatch") Boolean onlyTitleMatch);

    // ==================== T117：展示层聚合 ====================

    /**
     * T117：聚合用的<b>轻量行</b>（不分页，取全量）。
     *
     * <p>只取聚合真正需要的 7 列 —— 聚合键 {@code (source,title,company_name,city)}、
     * 代表行判定用的 {@code last_seen_at}、排序用的 {@code published_at}、以及 {@code id}。
     * <b>刻意不取 description / welfare / credibility_*</b>：这一层只负责"决定哪些行合成一张卡"，
     * 卡片要展示的字段在分页切出 20 张之后再按 id 取一次（见 {@link #selectListByIds}）。
     *
     * <p>为什么不在 SQL 里用窗口函数一次算完：分组、代表行、跨城统计三件事都要在
     * <b>同一份内存数据</b>上做（跨城统计还要跨组），拆成多条 SQL 反而更容易出现
     * "分页用的总数"与"卡片上的 groupCount"口径不一致 —— 那种不一致是对不出账的。
     *
     * <p>当前在招 1518 行 × 7 列 ≈ 60KB，实测这一条 SQL 是毫秒级。
     */
    List<Job> selectAggRows(@Param("keyword") String keyword,
                            @Param("city") String city,
                            @Param("district") String district,
                            @Param("experience") String experience,
                            @Param("salary") String salary,
                            @Param("education") String education,
                            @Param("industry") String industry,
                            @Param("companyScale") String companyScale,
                            @Param("source") String source,
                            @Param("credibilityLevel") String credibilityLevel,
                            @Param("filterByCredibilityLevel") boolean filterByCredibilityLevel,
                            @Param("salaryNumeric") boolean salaryNumeric,
                            @Param("salaryOverlap") boolean salaryOverlap,
                            @Param("provinceCities") List<String> provinceCities,
                            @Param("publishedWithinDays") Integer publishedWithinDays,
                            @Param("keywordScope") String keywordScope,
                            @Param("onlyTitleMatch") Boolean onlyTitleMatch);

    /**
     * T117：按 id 批量取列表列（聚合分页后只取当前页那 20 条）。
     *
     * <p>为什么必须重新查而不是复用 {@link #selectAggRows} 的结果：那一行只有 7 列，
     * 卡片要的薪资/学历/福利/可信度都没有。
     *
     * <p><b>返回顺序不保证与入参一致</b>（{@code IN} 的返回顺序由执行计划决定）——
     * 调用方（{@code JobServiceImpl}）按入参 id 顺序重排，否则聚合算出来的排序会被打乱。
     *
     * <p>{@code AND status = 1} 是刻意保留的：聚合完成到取详情之间如果有人把岗位下架，
     * 这一页会少一条（好过把已下架的岗位显示出来）。
     */
    List<Job> selectListByIds(@Param("ids") List<Long> ids);

    /**
     * T72 §3：城市筛选的**原始数据源** —— {@code job.city} 的全部原值 + 各自岗位数。
     *
     * <p>返回 {@code [{city: "广州天河区", cnt: 9}, …]}（属性名与 SQL 的列别名一致）。
     *
     * <p><b>为什么不让 SQL 直接把城市抽出来：</b>见 {@code JobMapper.xml} 里这条 select
     * 的注释 —— 老那版用字符个数正则猜城市边界，实测把「郑州管城回族区」切成「郑州管」。
     * 现在切分交给 {@code CityCatalog} 白名单，在 {@code JobServiceImpl#filterOptions}
     * 里做，这条 SQL 只负责取数。
     *
     * <p>按 {@code city} 分组而不是 {@code DISTINCT}：一级城市要按岗位数倒序排，
     * 顺带把 CNT 一起带回来，省一趟查询。
     *
     * @return 每项形如 {city: "广州天河区", cnt: 9}；当前 320 行数据下是 136 项
     */
    List<Map<String, Object>> selectCityValueCounts();

    /**
     * 行业筛选项：在招岗位里去重后的行业，按岗位数倒序（岗位多的行业排前面）。
     *
     * <p>为什么不用通用的 {@code DISTINCT + ORDER BY industry}（字典序）：行业取值
     * 可能有几十个，字典序意味着用户要在一长串里找，而"哪个行业岗位多"才是真正
     * 有用的排序信息。
     *
     * @return 例如 [互联网, 电子商务, 人工智能]
     */
    List<String> selectIndustries();

    /**
     * 公司规模筛选项：在招岗位里去重后的规模档位，**按规模从小到大**排。
     *
     * <p>必须显式排序而不是 {@code ORDER BY company_scale}：值是
     * "0-20人 / 20-99人 / 100-499人 / 1000-9999人 / 10000人以上" 这类字符串，
     * 字典序会得到 "0-20人, 100-499人, 1000-9999人, 10000人以上, 20-99人"
     * ——"100" 排在 "20" 前面，看着就是乱的。映射规则见 XML 里的 CASE。
     *
     * @return 例如 [0-20人, 20-99人, 100-499人, 500-999人, 1000-9999人, 10000人以上]
     */
    List<String> selectCompanyScales();

    /**
     * T19：不分页取回符合既有 5 维条件的在招岗位。
     *
     * <p>为什么需要它：{@code employerType} 与 {@code credibilityLevel} 是<b>算出来的</b>，
     * 库里没有对应列，SQL 无法直接 WHERE。又不能为了能筛就加列（T19 铁律 5 不改表结构）。
     * 所以过滤只能在内存里做 —— 那就需要一份<b>不分页</b>的全量结果集。
     *
     * <p>筛选条件的 SQL 与 {@link #searchJobs} 共用同一个 {@code <sql>} 片段，
     * 保证两条路径的口径永远一致，不会出现"列表页能筛出来、按身份筛就漏了"的漂移。
     *
     * <p>性能：当前在招岗位 249 行，全量取回再切页的开销可以忽略。
     * 只有当这个数字涨到万级时才需要改成列缓存 + SQL 过滤（那时再谈加列）。
     */
    List<Job> selectAllMatching(@Param("keyword") String keyword,
                                @Param("city") String city,
                                @Param("district") String district,
                                @Param("experience") String experience,
                                @Param("salary") String salary,
                                @Param("education") String education,
                                @Param("industry") String industry,
                                @Param("companyScale") String companyScale,
                                @Param("source") String source,
                                @Param("credibilityLevel") String credibilityLevel,
                                @Param("filterByCredibilityLevel") boolean filterByCredibilityLevel,
                                @Param("salaryNumeric") boolean salaryNumeric,
                                @Param("salaryOverlap") boolean salaryOverlap,
                                @Param("provinceCities") List<String> provinceCities,
                                @Param("publishedWithinDays") Integer publishedWithinDays,
                                @Param("keywordScope") String keywordScope,
                                @Param("onlyTitleMatch") Boolean onlyTitleMatch);

    /**
     * T92：只写可信度三列。
     *
     * <p><b>为什么不用 MyBatis-Plus 的 {@code updateById}</b>：
     * {@code credibility_signals} 是 JSON 列，Connector/J 走 {@code setString} 传参时
     * 会带上 binary 字符集，MySQL 侧直接拒绝（"Invalid JSON text"）。
     * 在 SQL 里显式 {@code CAST(? AS JSON)} 由服务端完成转换，绕开这个坑。
     *
     * <p>只更新这三列、按 id 定位，不会碰到这条岗位的其他字段。
     */
    int updateCredibility(@Param("id") Long id,
                          @Param("level") String level,
                          @Param("signalsJson") String signalsJson,
                          @Param("computedAt") java.time.LocalDateTime computedAt);

    /**
     * T92b：可信度统计的<b>冷路径专用</b>查询 —— 只取两列。
     *
     * <p>返回 {@code Map} 而不是 {@code Job}：一条完整的 Job 会顺带把
     * {@code raw_text}（平均 2.6KB）拉回来，892 条就是 3MB 传输，
     * 而统计只用到等级与信号清单这两列。
     *
     * <p>每行的键是 SQL 里显式写的别名 —— {@code level} / {@code signalsJson}，
     * 不依赖 {@code map-underscore-to-camel-case} 的开关状态。
     *
     * <p>⚠️ 与 {@link #selectAllMatchingForStats} 共用 {@code jobMatchConditions}，
     * WHERE 不会漂移；但两者列不同，选错会直接 NPE 而不是报编译错，改调用方时要看清楚。
     */
    List<Map<String, Object>> selectCredibilityStatsRows(@Param("keyword") String keyword,
                                                         @Param("city") String city,
                                                         @Param("district") String district,
                                                         @Param("experience") String experience,
                                                         @Param("salary") String salary,
                                                         @Param("education") String education,
                                                         @Param("industry") String industry,
                                                         @Param("companyScale") String companyScale,
                                                         @Param("source") String source,
                                                         @Param("salaryNumeric") boolean salaryNumeric,
                                                         @Param("salaryOverlap") boolean salaryOverlap,
                                                         @Param("provinceCities") List<String> provinceCities,
                                                         @Param("publishedWithinDays") Integer publishedWithinDays);

    /**
     * T92：统计专用的全量查询，与 {@link #selectAllMatching} 同条件，
     * 但<b>带 {@code credibility_signals}</b> 这一列。
     *
     * <p>为什么单开一条而不是让 selectAllMatching 一直 SELECT *：
     * 列表路径（一页 10~50 条）根本用不到信号 JSON，带上它等于每页白传几十 KB，
     * 正好抵消 T91 把 rawText 从响应里摘掉的收益。重的列只给真正需要它的调用方。
     *
     * <p>⚠️ 新增筛选维度时必须<b>同时</b>改这两条 —— 它们共用 {@code jobMatchConditions}
     * 片段，WHERE 不会漂移，但调用方选错了会出现"统计少几条"的静默差异。
     */
    List<Job> selectAllMatchingForStats(@Param("keyword") String keyword,
                                        @Param("city") String city,
                                        @Param("district") String district,
                                        @Param("experience") String experience,
                                        @Param("salary") String salary,
                                        @Param("education") String education,
                                        @Param("industry") String industry,
                                        @Param("companyScale") String companyScale,
                                        @Param("source") String source,
                                                        @Param("salaryNumeric") boolean salaryNumeric,
                                                        @Param("salaryOverlap") boolean salaryOverlap,
                                                        @Param("provinceCities") List<String> provinceCities,
                                                        @Param("publishedWithinDays") Integer publishedWithinDays);

    /**
     * 每个岗位的技能标签条数，一次查全表。
     *
     * <p>为什么批量查而不是逐条查：可信度信号 NO_SKILL_TAGS 需要每条岗位的技能数，
     * 逐条 COUNT 意味着列表页 10 条岗位打 10 次 SQL，翻一页再打 10 次。
     * 批量一次拿回后放进 Map 查表，查询次数与分页无关。
     *
     * @return 每项形如 {jobId: 219, cnt: 3}
     */
    @Select("SELECT job_id AS jobId, COUNT(*) AS cnt FROM job_skill GROUP BY job_id")
    List<Map<String, Object>> countSkillsByJob();

    /**
     * T107：一批岗位各自被用户标注的次数 + 其中待核实的条数。
     *
     * <p>一次 group by 拿全（与 {@link #countSkillsByJob} 同一个思路）：
     * 管理端列表一页 10 条，逐条查就是 10 次 SQL，翻一页再来 10 次。
     *
     * <p>{@code SUM(status = 0)} 在 MySQL 里返回 DECIMAL，用 {@code COUNT(CASE WHEN ...)}
     * 更稳（整数类型，JDBC 直接映射成 Long），也避免了"0 行时 SUM 返回 NULL"这个坑。
     *
     * @param ids 当前页的岗位 id（调用方已保证非空）
     * @return 每项形如 {@code {jobId: 219, cnt: 3, pendingCnt: 1}}；没有标注的岗位不会出现
     */
    @Select({
            "<script>",
            "SELECT job_id AS jobId, COUNT(*) AS cnt,",
            "       COUNT(CASE WHEN status = 0 THEN 1 END) AS pendingCnt",
            "  FROM job_offline_report",
            " WHERE job_id IN",
            "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>",
            " GROUP BY job_id",
            "</script>"
    })
    List<Map<String, Object>> countReportsByJobIds(@Param("ids") List<Long> ids);

    /**
     * T96 任务1：批量可信度专用 —— 一次取回 N 条岗位，<b>只取评估真正要读的列</b>。
     *
     * <p><b>为什么不用 {@code selectBatchIds}</b>：那会 SELECT *，把 {@code raw_text}
     * （平均 2.6KB/条）一起拉回来，50 条就是 130KB 白传。批量接口的意义就是"一次拿全"，
     * 若每次顺带搬一堆用不到的原始 JSON，省下的 19 次往返又会被传输吃掉。
     *
     * <p><b>列清单是照着 {@code CredibilityEvaluator#evaluate} 里实际读到的字段列的</b>
     * （{@code companyName / companyScale / description / id / industry / salaryRange /
     * sourceUrl / title}）加上报告要回显的 {@code credibility_*} 三列 ——
     * 评估器将来若新增字段，这里必须同步加列，否则会静默按 null 评估
     * （不报错，但结论偏了）。这一点写在这里就是为了让人知道该同步改哪里。
     *
     * @param ids 岗位 id（调用方已去重、已限流）
     * @return 库里存在的那些岗位；查不到的 id 不出现在结果里（调用方补 null）
     */
    List<Job> selectCredibilityInputs(@Param("ids") List<Long> ids);

    // ==================== T96 任务2：数据质量卡片 ====================

    /**
     * 按来源统计「岗位数 / 有 JD 数 / 有技能标签数」。
     *
     * <p><b>三个口径（答辩会被问，逐条写死在这里）</b>：
     * <ol>
     *   <li>{@code jobs}：{@code COUNT(DISTINCT j.id)} —— 用 DISTINCT 是因为下面
     *       LEFT JOIN 了 {@code job_skill}，一条岗位有多个技能会被连成多行，
     *       直接 {@code COUNT(*)} 会把岗位数算多。</li>
     *   <li>{@code withJd}：{@code description} <b>非空</b> 且 <b>字符数 ≥ jdMinLen</b>
     *       （字符数用 {@code CHAR_LENGTH}，不是 {@code LENGTH} —— 后者按字节算，
     *       utf8mb4 下一个汉字 3 字节，会把"50 个汉字"当成 150，阈值形同虚设）。</li>
     *   <li>{@code withSkills}：{@code COUNT(DISTINCT s.job_id)} —— 在 {@code job_skill}
     *       里出现过的岗位数，与验收 SQL
     *       {@code SELECT COUNT(DISTINCT job_id) FROM job_skill} 同口径（这里多一个来源过滤）。</li>
     * </ol>
     *
     * <p><b>只统计 {@code status = 1}</b>：与 {@code /api/job/freshness-stats} 保持一致，
     * 这样两个面板上的岗位总数能互相印证，不会出现"这边 1306、那边 1288"。
     *
     * @param jdMinLen 「有 JD」的字符数下界
     * @return 每项形如 {source: "boss", jobs: 353, withJd: 122, withSkills: 302}
     */
    List<Map<String, Object>> selectDataQualityBySource(@Param("jdMinLen") int jdMinLen);

    /**
     * 可信度等级分布（只数等级，不读 signals —— 卡片只需要"L1 有多少条"）。
     *
     * @return 每项形如 {level: "L1", cnt: 767}；未回填的行 level 为 null
     */
    List<Map<String, Object>> selectCredibilityLevelCounts();

    /**
     * 新鲜度三桶（<b>互斥</b>）：≤7 天 / 8–30 天 / >30 天，按采集时间 {@code created_at}。
     *
     * <p>为什么按 {@code created_at} 而不是 {@code updated_at}：见
     * {@code FreshnessUtils} 的类注释（S6 事故：回填两个字段把 159 行刷成当天，
     * 43 条陈旧数据从面板上凭空消失）。口径与本类保持一致，不另立一套。
     *
     * @return {last7d, last30d, older, total}；三桶之和恒等于 total
     */
    Map<String, Object> selectFreshnessBuckets();

    /**
     * 「同公司 + 同标题」的岗位数 ≥ {@code minCount} 的分组，用于 DUP_COMPANY_MANY_POSTS 信号。
     *
     * <p>只返回达到阈值的分组：不达标的分组对判定没有意义，没必要传回来。
     *
     * @return 每项形如 {companyName: "xx", title: "yy", cnt: 4}
     */
    @Select("SELECT company_name AS companyName, title AS title, COUNT(*) AS cnt "
            + "FROM job WHERE status = 1 GROUP BY company_name, title HAVING COUNT(*) >= #{minCount}")
    List<Map<String, Object>> countDuplicatePosts(@Param("minCount") int minCount);

    /**
     * 岗位类型分布，供管理端大盘的饼图使用。
     * job 表没有"岗位类型"字段，按 title 关键词归类。
     *
     * @return 每项形如 {name: "Java开发", value: 12}
     */
    List<Map<String, Object>> countByType();

    /** 在招岗位按企业的原始行业字段计数，空字符串表示未填写。 */
    List<Map<String, Object>> countByIndustry();

    /**
     * 采集概况汇总，一次查询同时算出四个指标。
     *
     * @return {today, week, sources, successRate}
     */
    Map<String, Object> crawlSummary();

    /**
     * 最近 days 天每天的入库量，供趋势图使用。
     * 没有数据的日期不会出现在结果里，由前端补 0。
     *
     * @return 每项形如 {date: "2026-09-11", count: 15}
     */
    List<Map<String, Object>> countByDate(@Param("days") int days);

    // ==================== T102：下架闭环 ====================

    /**
     * 批量刷新「最近一次被看到」：采集入库时，本批出现过的岗位都算"看到了"。
     *
     * <p><b>为什么按 source_url 而不是 id</b>：采集入库的入口拿到的就是 URL，
     * 重复判断也是用 URL 的 MD5，没有 id。用 source_url 顺手且与去重口径一致。
     *
     * <p>只更新 {@code last_seen_at} 与 {@code miss_count}，<b>不动 status</b>：
     * "列表里又出现了"不等于"应该自动恢复上线"（T102 / 任务2-4：不自动恢复，
     * 避免"今天恢复明天又下架"的抖动）。要不要恢复由人决定。
     *
     * @param urls   本批出现过的岗位 URL
     * @param seenAt 看到的时间（由调用方传同一个值，保证同一批的 last_seen_at 完全一致）
     * @return 受影响行数
     */
    @Update({
            "<script>",
            "UPDATE job SET last_seen_at = #{seenAt}, miss_count = 0",
            " WHERE status = 1 AND source_url IN",
            "<foreach collection='urls' item='url' open='(' separator=',' close=')'>#{url}</foreach>",
            "</script>"
    })
    int touchSeenBySourceUrls(@Param("urls") List<String> urls, @Param("seenAt") LocalDateTime seenAt);

    /**
     * 每日扫描的候选集：在招、但超过 {@code days} 天没被看到过。
     *
     * <p>走 {@code idx_status_seen(status, last_seen_at)}。
     * {@code last_seen_at IS NULL} 也算候选 —— 迁移时已用 created_at 兜底过一轮，
     * 之后新增的行都会带值，真出现 NULL 只可能是手工插入，按"从未确认过"处理是合理的。
     *
     * @param limit 单批上限，避免一次锁太多行
     */
    @Select("SELECT id FROM job "
            + " WHERE status = 1 "
            + "   AND (last_seen_at IS NULL OR last_seen_at < DATE_SUB(NOW(), INTERVAL #{days} DAY)) "
            + " ORDER BY id LIMIT #{limit}")
    List<Long> selectStaleIds(@Param("days") int days, @Param("limit") int limit);

    // ==================== T162：下架扫描的比例护栏（只读侧） ====================

    /**
     * 在招岗位总数（护栏的分母）。
     *
     * <p><b>为什么要单独一条 COUNT 而不是别处取数</b>：护栏的判定是
     * {@code 候选 / 在招 > 阈值}。分母必须与 {@link #countStaleJobs} 的
     * {@code status = 1} 口径<b>同一条 SQL 常量</b>，否则"分母含已下架"会让比例被系统性压低 ——
     * 那正是"护栏看起来在工作、实际永远拦不住"的情形。
     */
    @Select("SELECT COUNT(*) FROM job WHERE status = 1")
    long countActiveJobs();

    /**
     * 候选数（护栏的分子、预览里的 {@code candidates}）。
     *
     * <p><b>刻意不加 LIMIT</b>，与 {@link #selectStaleIds} 的可执行批次是两件事：
     * 批次上限（500）只约束"这一轮实际改多少行"，而判定"这次扫描占在招的百分之几"
     * 必须用<b>全量</b>候选。若拿批次长度当分子，1565 条会被算成 500/1637=30.6%，
     * 于是 30% 的阈值会把一次"几乎清空全站"的扫描判成"刚好越线一点点" —— 护栏等于没有。
     * 谓词与 {@link #selectStaleIds} 逐字一致，改一处必须改另一处。
     */
    @Select("SELECT COUNT(*) FROM job "
            + " WHERE status = 1 "
            + "   AND (last_seen_at IS NULL OR last_seen_at < DATE_SUB(NOW(), INTERVAL #{days} DAY))")
    long countStaleJobs(@Param("days") int days);

    /**
     * 候选按来源分布（预览里的 {@code bySource}）。
     *
     * <p>给的是"这一轮会被下架的是哪几个平台各多少条" —— 只有总数时，
     * 看到 95.6% 只能判断"不该跑"，看不出是"采集整体停了"还是"某个平台挂了"。
     *
     * @return 每项形如 {@code {source:"liepin", cnt:657}}，按条数降序
     */
    @Select("SELECT source AS source, COUNT(*) AS cnt FROM job "
            + " WHERE status = 1 "
            + "   AND (last_seen_at IS NULL OR last_seen_at < DATE_SUB(NOW(), INTERVAL #{days} DAY)) "
            + " GROUP BY source ORDER BY cnt DESC")
    List<Map<String, Object>> countStaleBySource(@Param("days") int days);

    /**
     * 候选样本（预览里的 {@code sample}，最多 {@code limit} 条）。
     *
     * <p>为什么一定要给样本：1565 这个数字本身没法证伪。可一旦看到
     * "连今天刚上线的岗位也在候选里"，就能立刻判断"这不是岗位失效，是采集停了" ——
     * 这是给操作人（和答辩时的老师）留的<b>反证入口</b>。
     *
     * <p>排序用 {@code last_seen_at DESC}：先看"最新鲜的那批都过期了"最有说服力，
     * 比按 id 取前 10 条（可能全是古代行）信息量大得多。NULL 排最后（MySQL ASC 时 NULL 在前，
     * 这里 DESC 天然把 NULL 放末尾）。
     */
    @Select("SELECT id, title, source, last_seen_at AS lastSeenAt FROM job "
            + " WHERE status = 1 "
            + "   AND (last_seen_at IS NULL OR last_seen_at < DATE_SUB(NOW(), INTERVAL #{days} DAY)) "
            + " ORDER BY last_seen_at DESC, id DESC LIMIT #{limit}")
    List<Map<String, Object>> selectStaleSample(@Param("days") int days, @Param("limit") int limit);

    /**
     * 批量下架（只对仍在招的行生效，重复调用安全）。
     *
     * <p>用显式 SET 而不是 updateById：{@code offline_at} 这类"可能要保持 NULL"的列，
     * 在别的场景下需要能被置空，而 updateById 会忽略 null。
     */
    @Update({
            "<script>",
            "UPDATE job SET status = 0, offline_at = #{offlineAt}, offline_reason = #{reason},",
            "       updated_at = #{offlineAt}",
            " WHERE status = 1 AND id IN",
            "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>",
            "</script>"
    })
    int offlineBatch(@Param("ids") List<Long> ids,
                     @Param("offlineAt") LocalDateTime offlineAt,
                     @Param("reason") String reason);

    /**
     * T123：把"采集端确认已过期"的一批岗位落成下架（{@code offline_reason='job_expired'}）。
     *
     * <p>与 {@link #offlineBatch} 的两点差别，都不是随手加的：
     * <ol>
     *   <li><b>要 {@code miss_count + 1}</b>：这一列的口径就是"详情没命中的次数"
     *       （见 {@code Job#missCount} 的注释）。过期页正是这个口径最典型的来源，
     *       不累加的话，"被采过但打不开"的岗位与"从未采过"的岗位在库里没有区别，
     *       以后想按 miss_count 排优先级补采就没了依据；</li>
     *   <li><b>只对 {@code status=1} 生效</b>：与 {@code offlineBatch} 一致 ——
     *       重复调用天然幂等，已经下架的行一个字节都不动（否则 {@code offline_at}
     *       会被每次重跑刷新，"什么时候下架的"就永远说不清了）。</li>
     * </ol>
     *
     * <p><b>调用方必须整批一次性提交</b>（T123 工单第 1.3 条）：这一批的标记要么全写、
     * 要么全不写。中途发现"对照探测也 404"就整批不调用本方法 —— 因为已经写进去的
     * 是撤销不了的（没有"改回上架"的业务语义，改回去等于把死号放回列表）。
     *
     * @param ids       待标记的岗位 id（调用方保证非空 —— 空列表拼出 {@code IN ()} 是语法错误）
     * @param offlineAt 下架时刻（由调用方给同一个值，保证同批的 offline_at 完全一致）
     * @param reason    下架原因，T123 用 {@code job_expired}
     * @return 实际受影响行数（可能小于 ids.size()：其中有行已被别处下架）
     */
    @Update({
            "<script>",
            "UPDATE job SET status = 0, offline_reason = #{reason}, offline_at = #{offlineAt},",
            "       miss_count = IFNULL(miss_count, 0) + 1, updated_at = #{offlineAt}",
            " WHERE status = 1 AND id IN",
            "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>",
            "</script>"
    })
    int offlineExpiredBatch(@Param("ids") List<Long> ids,
                            @Param("offlineAt") LocalDateTime offlineAt,
                            @Param("reason") String reason);

    /**
     * T123：挑一条"已知活着"的岗位，作为对照探测的目标。
     *
     * <p>为什么需要它：判"这批 NOT_FOUND 是真过期"还是"我们被封了"，唯一的区分办法是
     * <b>拿一条确定还活着的岗位去探一次</b> —— 它也被判 NOT_FOUND 就说明问题在我们这边。
     * 这条对照必须从<b>库里</b>挑，不能从本批里挑：本批可能一条活的都没有（过期扎堆时正是如此）。
     *
     * <p>挑选口径：{@code status=1}（在招）+ {@code jd_text} 已达"有 JD"阈值
     * （说明它<b>最近被成功采到过</b>，不是僵尸行）+ 有 {@code source_job_id}（能直取）。
     * 排序按 {@code updated_at DESC} —— 取"刚被写过的那条"，它活着的概率最高。
     *
     * <p>返回 null 表示挑不出来（该平台还没有任何成功采到过 JD 的岗位）。
     * <b>调用方必须把 null 当"无法对照"→ 不标记</b>，而不是"那就默认它活着"。
     *
     * @param source 平台键（{@code liepin}）
     * @param minLen "有 JD"的字符数下界，与 {@code JobIngestServiceImpl.JD_MIN_LENGTH} 同值
     */
    @Select("SELECT id, source, title, city, "
            + "       company_name AS companyName, "
            + "       source_url   AS sourceUrl, "
            + "       source_job_id AS sourceJobId, "
            + "       CHAR_LENGTH(IFNULL(jd_text, '')) AS jdLen "
            + "  FROM job "
            + " WHERE source = #{source} AND status = 1 "
            + "   AND CHAR_LENGTH(IFNULL(jd_text, '')) >= #{minLen} "
            + "   AND source_job_id IS NOT NULL AND source_job_id <> '' "
            + " ORDER BY updated_at DESC, id DESC LIMIT 1")
    JdBackfillTarget selectProbeJob(@Param("source") String source, @Param("minLen") int minLen);

    /**
     * 已下架岗位数（数据质量卡片）。
     *
     * <p>口径：{@code status=0 AND offline_reason IS NOT NULL} —— 只数"真的下架过"的，
     * 不把 T78 用户投稿待审（status=0 且 reason 为空）算进去，否则卡片上的数字
     * 会被"待审队列"污染，管理员会以为平台上大量岗位失效了。
     */
    @Select("SELECT COUNT(*) FROM job WHERE status = 0 AND offline_reason IS NOT NULL")
    long countOffline();

    /**
     * 按原因分组的已下架数（用于卡片展开时看构成）。
     *
     * @return 每项形如 {reason: "detail_404", cnt: 4}
     */
    @Select("SELECT offline_reason AS reason, COUNT(*) AS cnt FROM job "
            + " WHERE status = 0 AND offline_reason IS NOT NULL "
            + " GROUP BY offline_reason ORDER BY cnt DESC")
    List<Map<String, Object>> countOfflineByReason();

    /**
     * T116：按平台岗位 ID 判重 —— 入库第一优先级的查询。
     *
     * <p><b>只回 id</b>，不把整行捞回来：这个调用在每条采集记录上都会执行一次
     * （一批几十条），而命中之后要么补 JD（按 id 定位）、要么只是"见过一次"
     * （按 id 刷 last_seen_at），两件事都不需要别的列。
     *
     * <p>{@code source_job_id IS NOT NULL} 显式写上：虽然 {@code = #{sourceJobId}}
     * 在参数为 null 时本来就匹配不到 NULL（三值逻辑），但写死它能让"NULL 不参与判重"
     * 这条规则在 SQL 里可见 —— 不依赖读代码的人记住这个 MySQL 细节。
     *
     * <p>走 {@code uk_source_jobid(source, source_job_id)} 唯一索引，等值查找。
     *
     * @return 命中行的 id；没有返回 {@code null}（调用方继续走 URL hash 兜底/插入）
     */
    @Select("SELECT id FROM job "
            + " WHERE source = #{source} AND source_job_id = #{sourceJobId} "
            + "   AND source_job_id IS NOT NULL "
            + " LIMIT 1")
    Long selectIdBySourceJobId(@Param("source") String source,
                               @Param("sourceJobId") String sourceJobId);

    /**
     * T116：给"按平台 ID 判重命中"的岗位批量刷新 {@code last_seen_at}。
     *
     * <p>为什么必须单独有这个方法：判重命中时，本次采集给的 URL 可能与库里那行的
     * {@code source_url} 不一样（这正是 T116 要治的场景），于是
     * {@link #touchSeenBySourceUrls} 按 URL 匹配不到它 —— 那条岗位的
     * {@code last_seen_at} 永远不会被刷新，7 天后会被 {@code not_in_list_7d} 扫描
     * 判成下架。这是**静默错误**：扫描照跑，只是把在招的岗位下架了。
     *
     * <p>语义与 {@link #touchSeenBySourceUrls} 完全一致：只更新
     * {@code last_seen_at} / {@code miss_count}，<b>不动 status</b>
     * （T102 任务2-4：不自动恢复上线）。
     */
    @Update({
            "<script>",
            "UPDATE job SET last_seen_at = #{seenAt}, miss_count = 0",
            " WHERE status = 1 AND id IN",
            "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>",
            "</script>"
    })
    int touchSeenByIds(@Param("ids") List<Long> ids, @Param("seenAt") LocalDateTime seenAt);

    /**
     * T116：给"URL 命中、但平台 ID 列还是空"的老行补上平台岗位 ID（自愈）。
     *
     * <p>什么时候会发生：回填脚本执行之后、服务重启之前新插的行；
     * 或者某个来源的回填正则没覆盖到、而 Java 侧识别出来了。
     * 补上之后这条岗位就进入"按平台 ID 判重"的正常轨道，下次换 URL 再来也能命中。
     *
     * <p>{@code AND source_job_id IS NULL} 让它是幂等的：已经有 ID 的行一个字节都不改
     * （避免把人工修正过的值覆盖掉）。
     */
    @Update("UPDATE job SET source_job_id = #{sourceJobId} "
            + " WHERE source_url = #{sourceUrl} AND source_job_id IS NULL")
    int updateSourceJobIdBySourceUrl(@Param("sourceUrl") String sourceUrl,
                                     @Param("sourceJobId") String sourceJobId);

    // ==================== T112：JD 增量补写（A 日常路径 / B 存量批量） ====================

    /**
     * T112/A：判重命中时，把本次采到的 JD 补写进已有行（<b>按 source_url 定位</b>）。
     *
     * <p><b>WHERE 里的第二个条件才是本方法的全部安全性所在</b>：
     * {@code jd_text IS NULL OR CHAR_LENGTH(jd_text) < minLength} —— 库里已有合格 JD 的行
     * 一律不匹配，于是：
     * <ul>
     *   <li>不会覆盖更好的正文（新采到的不一定比旧的完整）；</li>
     *   <li>天然幂等 —— 同一批数据重跑第二次，返回 0 行，什么都不会变。</li>
     * </ul>
     *
     * <p><b>为什么按 source_url 而不是 id</b>：A 这条路径（{@code JobIngestServiceImpl#ingest}）
     * 手里只有采集端给的 URL，没有 id —— 判重用的也是 URL 的 MD5，两者口径一致。
     *
     * <p><b>只写三列，故意不写 {@code updated_at}</b>：那会让这条岗位看起来"刚更新过"，
     * 而新鲜度面板和"多久没重采"的判断都建立在时间列上（S6 事故就是这么来的）。
     * {@code description}（标签串，T19 的解析输入）与 {@code status} 一并不动。
     *
     * @param sourceUrl 职位详情页 URL（与 spider_log 的指纹同源）
     * @param jdText    JD 正文，调用方已保证长度 ≥ minLength
     * @param jdSource  正文来源：detail / raw_fallback（取值与入库时一致）
     * @param seenAt    本次"看到"的时间
     * @param minLength 「有 JD」的字符数下界，与 {@code JD_MIN_LENGTH} 同值
     * @return 受影响行数：1 = 真的补上了；0 = 库里已有 JD 或 URL 对不上
     */
    @Update("UPDATE job SET jd_text = #{jdText}, jd_source = #{jdSource}, last_seen_at = #{seenAt} "
            + " WHERE source_url = #{sourceUrl} "
            + "   AND (jd_text IS NULL OR CHAR_LENGTH(jd_text) < #{minLength})")
    int backfillJdBySourceUrl(@Param("sourceUrl") String sourceUrl,
                              @Param("jdText") String jdText,
                              @Param("jdSource") String jdSource,
                              @Param("seenAt") LocalDateTime seenAt,
                              @Param("minLength") int minLength);

    /**
     * T112/B：同 {@link #backfillJdBySourceUrl}，按主键定位，<b>不动 {@code last_seen_at}</b>。
     *
     * <p>为什么 B 不写 {@code last_seen_at}：A 那一路本来就是"列表里又出现了"，
     * 刷 last_seen_at 名副其实；而 B 是"专门去补一条老岗位的正文"，
     * 并没有证明这条岗位还在招 —— 拿它去刷新"最近一次看到"，
     * 会让 {@code not_in_list_7d} 的下架扫描永远扫不到它（静默错误：扫描照跑，
     * 但该下架的岗位一直不下架）。所以 B 只写 JD 两列。
     */
    @Update("UPDATE job SET jd_text = #{jdText}, jd_source = #{jdSource} "
            + " WHERE id = #{id} "
            + "   AND (jd_text IS NULL OR CHAR_LENGTH(jd_text) < #{minLength})")
    int backfillJdById(@Param("id") Long id,
                       @Param("jdText") String jdText,
                       @Param("jdSource") String jdSource,
                       @Param("minLength") int minLength);

    // ==================== T165：智联走「本地从 raw_text 提取」补 JD ====================

    /**
     * T165：只取一行的 {@code raw_text}（本地提取的原料）。
     *
     * <p><b>为什么单独一条查询，不并进 {@link #selectJdBackfillBySource}</b>：
     * 那条 SQL 的注释里写着"不 SELECT raw_text（平均 2.6KB）"—— 一批 50 条
     * 就是 130KB 白传，而且只有智联那一支用得上。智联这批本来<b>一条平台请求都不发</b>，
     * 一次主键查询的代价（毫秒级、纯本地库）远比让每一批都多传 130KB 划算。
     *
     * @return 原始凭证；行不存在或该列为 NULL 时返回 null（调用方按"没有正文"处理）
     */
    @Select("SELECT raw_text FROM job WHERE id = #{id}")
    String selectRawTextById(@Param("id") Long id);

    /**
     * T165：从 {@code raw_text} 提取出的正文落库（来源固定 {@code raw_fallback}）。
     *
     * <p>与 {@link #backfillJdById} 只差一个条件 —— 但它差的是本单验收第 5 条：
     * <pre>
     *   AND (jd_source IS NULL OR jd_source &lt;&gt; 'detail')
     * </pre>
     * 「更长的行不许被覆盖」由 {@code CHAR_LENGTH(jd_text) < minLength} 兜住；
     * 「已是 detail 的行不许被覆盖」长度那条兜不住 —— 一条命中关键词、但只有 60 字的
     * {@code detail} 正文（{@code isJdLike} 认关键词优先，不看长度）会被 {@code raw_fallback} 顶掉，
     * 而 detail 是"采集端明确给的正文"，质量等级高于本地回退，不该被降级。
     *
     * <p>为什么不直接改 {@link #backfillJdById}：那条同时是 BOSS / 猎聘详情写入的落口，
     * 加条件会改变它们的既有口径（本单只管智联）。要合并时应当单独开一单，
     * 把"detail 不可被回退覆盖"当成全局规则来评。
     *
     * <p>返回值：1 = 真的写进去了；0 = 已有合并格 JD / 已是 detail / id 不存在，
     * 全部是"正常的没写"（调用方记 skipped，不记 failed）。
     */
    @Update("UPDATE job SET jd_text = #{jdText}, jd_source = #{jdSource} "
            + " WHERE id = #{id} "
            + "   AND (jd_text IS NULL OR CHAR_LENGTH(jd_text) < #{minLength}) "
            + "   AND (jd_source IS NULL OR jd_source <> 'detail')")
    int backfillJdFromRawById(@Param("id") Long id,
                              @Param("jdText") String jdText,
                              @Param("jdSource") String jdSource,
                              @Param("minLength") int minLength);

    /**
     * T163：给一行补写 BOSS 的 {@code security_id}，<b>只在原值为空时写</b>。
     *
     * <p>为什么带 {@code AND (security_id IS NULL OR security_id = '')}：
     * 与 T112 补 JD 同一条纪律 —— "只在原来没有时写"，重复采集不会反复覆盖同一列，
     * diff 干净、且"这个值是哪一次采集进来的"仍然可追。返回值 0 表示
     * ①这行已经有值了（正常，不是失败），或 ②id 不存在。
     *
     * <p>为什么不写 {@code updated_at}：这不是"岗位信息变了"，只是补了一个
     * 回填用的引用键。刷 updated_at 会让管理端列表的"最近更新"出现一批
     * 什么都没变的行（与 T112 按 id 补 JD 不写 last_seen_at 是同一个判断）。
     */
    @Update("UPDATE job SET security_id = #{securityId} "
            + " WHERE id = #{id} "
            + "   AND (security_id IS NULL OR security_id = '')")
    int updateSecurityIdIfAbsent(@Param("id") Long id,
                                 @Param("securityId") String securityId);

    /**
     * T163：{@code spider_log} 判重命中时按 URL 补写 {@code security_id}。
     *
     * <p>这一路只知道 URL（{@code source_job_id} 抽出来了的话早就走了按 id 那支），
     * 所以定位键只能是 {@code source_url} —— 与 T116 的
     * {@link #updateSourceJobIdBySourceUrl} 完全同构，包括"只在空时写"这条闸。
     */
    @Update("UPDATE job SET security_id = #{securityId} "
            + " WHERE source_url = #{sourceUrl} "
            + "   AND (security_id IS NULL OR security_id = '')")
    int updateSecurityIdBySourceUrl(@Param("sourceUrl") String sourceUrl,
                                    @Param("securityId") String securityId);

    /**
     * T112/B：按来源取一批待补 JD 的岗位（{@code ORDER BY id}，顺序稳定 ⇒ 可复跑）。
     *
     * <p><b>只取回填要用的列</b>：回填只需要 id / source / title / city / company_name /
     * source_url，加上判断"是不是已经有 JD"的 {@code CHAR_LENGTH(jd_text)}。
     * 不 SELECT * 是因为 {@code raw_text} 平均 2.6KB、{@code jd_text} 本身就是要跳过的那列，
     * 全取回来纯属白传（与 T96 的 {@code selectCredibilityInputs} 同一个理由）。
     *
     * <p>列别名显式写成驼峰，不依赖 {@code map-underscore-to-camel-case} 的开关
     * （那个开关一旦关掉，{@code company_name} 会静默映射成 null —— 不报错，只是重搜关键词变空）。
     *
     * <p>T120 加了 {@code source_job_id}：猎聘那条路<b>不重搜</b>，直接拿这个 ID 点开详情页。
     * 它是 varchar(64) 的短列，取回成本可以忽略，却决定了"要不要花 1~2 次搜索"。
     *
     * <p>T163 加 {@code security_id}：BOSS 那条路从此也能<b>不重搜</b>（前提是这行有值）。
     * 列宽 255、值约 200 字符，一批 10~50 条最多多取 ~10KB —— 换来的是
     * "每批最多 2 次搜索"变成"0 次"，这笔账没有犹豫的余地。
     */
    @Select({
            "<script>",
            "SELECT id, source, title, city,",
            "       company_name AS companyName,",
            "       source_url   AS sourceUrl,",
            "       source_job_id AS sourceJobId,",
            "       security_id  AS securityId,",
            "       CHAR_LENGTH(IFNULL(jd_text, '')) AS jdLen",
            "  FROM job",
            " WHERE source = #{source}",
            "<if test='onlyMissing'>",
            "   AND (jd_text IS NULL OR CHAR_LENGTH(jd_text) &lt; #{minLen})",
            "</if>",
            // T140：按"最近还见过"倒序取，而不是按 id 正序。
            // 原来 ORDER BY id 永远从最老的 10-20 那批开始 —— 那些岗位在平台上早没了，
            // 实测 boss limit=2 两次都是 id=30/31 的僵尸岗位 → notFound=2/2，
            // 看起来像"补 JD 功能坏了"，其实是在反复撞死号。
            // last_seen_at 为空时排最后（NULL 在 DESC 里天然靠后），id DESC 保证同批稳定。
            " ORDER BY last_seen_at DESC, id DESC LIMIT #{limit}",
            "</script>"
    })
    List<JdBackfillTarget> selectJdBackfillBySource(@Param("source") String source,
                                                    @Param("onlyMissing") boolean onlyMissing,
                                                    @Param("minLen") int minLen,
                                                    @Param("limit") int limit);

    /**
     * T112/B：按 id 取待补 JD 的岗位，列与 {@link #selectJdBackfillBySource} 相同。
     *
     * <p>调用方需保证 {@code ids} 非空（空列表拼出的 SQL 是 {@code IN ()}，直接语法错误）。
     */
    @Select({
            "<script>",
            "SELECT id, source, title, city,",
            "       company_name AS companyName,",
            "       source_url   AS sourceUrl,",
            "       source_job_id AS sourceJobId,",
            "       security_id  AS securityId,",
            "       CHAR_LENGTH(IFNULL(jd_text, '')) AS jdLen",
            "  FROM job",
            " WHERE id IN",
            "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>",
            " ORDER BY id",
            "</script>"
    })
    List<JdBackfillTarget> selectJdBackfillByIds(@Param("ids") List<Long> ids);
}
