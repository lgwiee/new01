package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.job.entity.Job;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

@Mapper
public interface JobMapper extends BaseMapper<Job> {

    IPage<Job> searchJobs(Page<Job> page, 
                          @Param("keyword") String keyword,
                          @Param("city") String city,
                          @Param("experience") String experience,
                          @Param("education") String education);

    /**
     * 城市级筛选项：把 job.city 的「城市+区县」拼值（如 广州增城区）抽成纯城市（广州），去重后返回。
     *
     * <p>为什么不在 Java 里 split：这是「把一列的值映射到另一组值」的集合运算，
     * 交给数据库一次 DISTINCT 就完了；拉 43 行（以后可能几万行）到内存再在应用层
     * 去重排序，纯属浪费。
     *
     * <p>抽取规则见 {@code JobMapper.xml} 里这条 select 的注释（两段式正则的原因）。
     *
     * @return 已去重、已按字典序排好的纯城市名，例如 [广州, 武汉, 长沙]
     */
    List<String> selectCityLevels();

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