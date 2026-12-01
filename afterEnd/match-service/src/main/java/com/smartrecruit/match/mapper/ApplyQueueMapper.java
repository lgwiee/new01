package com.smartrecruit.match.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.match.entity.ApplyQueue;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/**
 * T221 审阅队列的数据访问。
 *
 * <p>与项目既有做法一致：六个服务共用同一个 {@code smart_resume} 库，
 * 这里只读写本单新建的两张表；读简历也直接读同源库（不触发 Feign，
 * 因为检索链路里没有请求上下文 token 可透传，且只需要三列）。
 */
@Mapper
public interface ApplyQueueMapper extends BaseMapper<ApplyQueue> {

    /** 顶部统计卡：各状态计数。 */
    @Select("SELECT status, COUNT(*) AS cnt FROM apply_queue WHERE user_id = #{userId} GROUP BY status")
    List<Map<String, Object>> countByStatus(@Param("userId") Long userId);

    /** T230 两个分组的角标：按来源计数（不分状态）。老库没跑 DDL 时这一句会报错，所以 DDL 必须先行。 */
    @Select("SELECT source, COUNT(*) AS cnt FROM apply_queue WHERE user_id = #{userId} GROUP BY source")
    List<Map<String, Object>> countBySource(@Param("userId") Long userId);

    /**
     * T230「冲突即更新」：同一会话再次被拉到时，刷新最后一句、把来源升为 INBOUND、刷新时间。
     *
     * <p>只碰这三样，<b>不碰 status / score / greeting</b> —— 用户已经通过、跳过、发过的结论不能被同步抹掉。
     *
     * <p>{@code NOT (inbound_summary <=> #{summary})}：NULL 安全比较，<b>最后一句没变就一行都不写</b>。
     * 这是"重复 sync 不重复"的第二层：第一层是 {@code uk_user_url} 挡住重复插入，
     * 这一层保证重复调用不产生无意义的更新（时间戳也不会被白白刷新）。
     * 只有 SEARCH 行第一次被对方联系时，才会因为 summary 从 NULL 变成有值而命中。
     */
    @Update("UPDATE apply_queue SET inbound_summary = #{summary}, source = 'INBOUND', created_at = NOW() "
            + "WHERE id = #{queueId} AND user_id = #{userId} AND NOT (inbound_summary <=> #{summary})")
    int touchInbound(@Param("userId") Long userId, @Param("queueId") Long queueId,
                     @Param("summary") String summary);

    /**
     * 24 小时去重：同用户同链接是否已经成功发过（§3 采集端也会挡一道，这里先挡）。
     *
     * <p>只认 SENT + sent_at，不认 APPROVED —— "通过了但还没发"不算骚扰。
     */
    @Select("SELECT * FROM apply_queue WHERE user_id = #{userId} AND job_url = #{jobUrl} "
            + "AND status = 'SENT' AND sent_at > DATE_SUB(NOW(), INTERVAL 24 HOUR) "
            + "ORDER BY sent_at DESC LIMIT 1")
    ApplyQueue findRecentSent(@Param("userId") Long userId, @Param("jobUrl") String jobUrl);

    @Select("SELECT id, title, company_name, city, salary_range, source_url FROM job WHERE id = #{jobId}")
    JobDetailDTO selectLocalJob(@Param("jobId") Long jobId);

    @Select("SELECT id FROM job WHERE status = 1 "
            + "AND BINARY SUBSTRING_INDEX(SUBSTRING_INDEX(source_url, '?', 1), '#', 1) = BINARY #{jobUrl} "
            + "ORDER BY id LIMIT 1")
    Long findLocalJobId(@Param("jobUrl") String jobUrl);

    @Select("""
            <script>
            SELECT id, source_url FROM job
            WHERE BINARY SUBSTRING_INDEX(SUBSTRING_INDEX(source_url, '?', 1), '#', 1) IN
            <foreach collection="postings" item="posting" open="(" separator="," close=")">
                BINARY #{posting}
            </foreach>
            ORDER BY id
            </script>
            """)
    List<JobDetailDTO> selectLocalPostings(@Param("postings") List<String> postings);

    @Select("SELECT * FROM apply_queue WHERE user_id = #{userId} "
            + "AND BINARY SUBSTRING_INDEX(SUBSTRING_INDEX(job_url, '?', 1), '#', 1) = BINARY #{jobUrl} "
            + "ORDER BY (status = 'SENT') DESC, id DESC LIMIT 1")
    ApplyQueue findByPosting(@Param("userId") Long userId, @Param("jobUrl") String jobUrl);

    @Update("UPDATE apply_queue SET job_id = #{jobId} WHERE id = #{queueId} AND user_id = #{userId}")
    void associateJob(@Param("userId") Long userId, @Param("queueId") Long queueId, @Param("jobId") Long jobId);

    /** 当前用户最近一份简历（只需要期望城市/薪资与 resumeId）。没简历时返回 null。 */
    @Select("SELECT id, user_id, full_name, email, phone, summary, expected_city, expected_salary "
            + "FROM resume WHERE user_id = #{userId} ORDER BY id DESC LIMIT 1")
    ResumeDTO selectLatestResumeByUserId(@Param("userId") Long userId);

    @Select("SELECT id, user_id, full_name, email, phone, summary, expected_city, expected_salary, version, file_url, updated_at "
            + "FROM resume WHERE user_id = #{userId} AND id = #{resumeId} AND parse_status = 1")
    ResumeDTO selectOwnedResume(@Param("userId") Long userId, @Param("resumeId") Long resumeId);
}
