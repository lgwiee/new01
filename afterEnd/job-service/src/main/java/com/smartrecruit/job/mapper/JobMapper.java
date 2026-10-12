package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.job.entity.Job;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface JobMapper extends BaseMapper<Job> {

    IPage<Job> searchJobs(Page<Job> page,
                          @Param("keyword") String keyword,
                          @Param("city") String city,
                          @Param("district") String district,
                          @Param("experience") String experience,
                          @Param("education") String education,
                          @Param("industry") String industry,
                          @Param("companyScale") String companyScale,
                          @Param("source") String source);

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
                                @Param("education") String education,
                                @Param("industry") String industry,
                                @Param("companyScale") String companyScale,
                                @Param("source") String source);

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
}