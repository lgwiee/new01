package com.smartrecruit.match.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.match.entity.MatchRecord;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface MatchRecordMapper extends BaseMapper<MatchRecord> {

    List<MatchRecord> selectByUserId(Long userId);

    List<MatchRecord> selectByResumeId(Long resumeId);

    MatchRecord selectByUserAndJob(Long userId, Long jobId);
}
