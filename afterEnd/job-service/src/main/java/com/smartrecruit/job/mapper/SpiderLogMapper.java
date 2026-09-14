package com.smartrecruit.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.job.entity.SpiderLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SpiderLogMapper extends BaseMapper<SpiderLog> {

    /**
     * 按 URL 指纹判断该职位是否已采集过。
     */
    @Select("SELECT COUNT(1) FROM spider_log WHERE url_hash = #{urlHash}")
    int countByUrlHash(@Param("urlHash") String urlHash);
}
