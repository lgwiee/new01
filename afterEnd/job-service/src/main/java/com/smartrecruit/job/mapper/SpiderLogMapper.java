package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.job.entity.SpiderLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface SpiderLogMapper extends BaseMapper<SpiderLog> {

    /**
     * 按 URL 指纹判断该职位是否已采集过。
     */
    @Select("SELECT COUNT(1) FROM spider_log WHERE url_hash = #{urlHash}")
    int countByUrlHash(@Param("urlHash") String urlHash);

    /**
     * T19：取回全部采集指纹，供 VERIFIED_SOURCE 信号做内存比对。
     *
     * <p>为什么不逐条 COUNT：可信度评估要对<b>一整页</b>岗位判"是否可溯源"，
     * 逐条打 SQL 就是典型的 N+1。当前 spider_log 只有 250 行，
     * 一次全量取回放进 Set 查表，查询次数与页大小无关。
     *
     * <p>这个数涨到十万级时应该改成 {@code WHERE url_hash IN (...)} 的批量查询，
     * 但那是另一个量级的问题，现在不做（不做没必要的优化）。
     */
    @Select("SELECT url_hash FROM spider_log")
    List<String> selectAllUrlHashes();
}
