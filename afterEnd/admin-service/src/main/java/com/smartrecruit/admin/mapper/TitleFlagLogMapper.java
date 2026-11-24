package com.smartrecruit.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.admin.entity.TitleFlagLog;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * T216：写标题命中日志。
 *
 * <p>不能用 BaseMapper.insert：同一任务多页/多批会命中同一规则若干次，
 * 必须靠 {@code uk_task_rule(task_id, rule_id)} 在 DB 层聚合，
 * 所以这里显式走 ON DUPLICATE KEY UPDATE，写入幂等。
 */
@Mapper
public interface TitleFlagLogMapper extends BaseMapper<TitleFlagLog> {

    @Insert("INSERT INTO title_flag_log "
            + "(task_id, rule_id, pattern, action, source_job_id, job_id, title, created_at) "
            + "VALUES (#{taskId}, #{ruleId}, #{pattern}, #{action}, #{sourceJobId}, #{jobId}, "
            + "#{title}, NOW()) "
            + "ON DUPLICATE KEY UPDATE "
            + "title = VALUES(title), "
            + "source_job_id = COALESCE(VALUES(source_job_id), source_job_id), "
            + "job_id = COALESCE(VALUES(job_id), job_id)")
    int upsert(TitleFlagLog log);

    @Select("SELECT task_id AS taskId, rule_id AS ruleId, action, title "
            + "FROM title_flag_log WHERE task_id = #{taskId} ORDER BY rule_id")
    List<Map<String, Object>> listByTask(Long taskId);
}
