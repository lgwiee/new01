package com.smartrecruit.match.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.match.entity.MatchRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.util.List;

@Mapper
public interface MatchRecordMapper extends BaseMapper<MatchRecord> {

    List<MatchRecord> selectByUserId(Long userId);

    List<MatchRecord> selectByResumeId(Long resumeId);

    MatchRecord selectByUserResumeAndJob(@Param("userId") Long userId, @Param("resumeId") Long resumeId,
                                        @Param("jobId") Long jobId);

    @Update("UPDATE match_record SET match_score = #{score}, score_detail = #{detail} WHERE id = #{id}")
    void updateScore(@Param("id") Long id, @Param("score") BigDecimal score, @Param("detail") String detail);
}
