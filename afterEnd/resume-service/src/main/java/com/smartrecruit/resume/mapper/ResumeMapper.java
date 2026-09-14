package com.smartrecruit.resume.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.resume.entity.Resume;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

@Mapper
public interface ResumeMapper extends BaseMapper<Resume> {

    List<Resume> selectByUserId(Long userId);

    /**
     * 解析概况，一次查询算出前端大盘要的四个计数。
     * parse_status：0=解析中, 1=成功, 2=失败。
     *
     * @return {total, success, failed, pending}
     */
    Map<String, Object> parseSummary();

    /**
     * 最近 days 天每天的简历上传量，供趋势图使用。
     * 没有数据的日期不会出现在结果里，由前端补 0。
     *
     * @return 每项形如 {date: "2026-09-11", count: 3}
     */
    List<Map<String, Object>> countByDate(@Param("days") int days);
}