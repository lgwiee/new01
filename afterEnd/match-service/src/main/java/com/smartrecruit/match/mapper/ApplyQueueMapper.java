package com.smartrecruit.match.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartrecruit.match.entity.ApplyQueue;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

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

    /** 按 {@code score DESC, created_at DESC} 取某用户的队列（§2 的排序口径）。 */
    @Select("<script>SELECT * FROM apply_queue WHERE user_id = #{userId} "
            + "<if test='status != null and status != \"\"'> AND status = #{status} </if> "
            + "<if test='batchId != null and batchId != \"\"'> AND batch_id = #{batchId} </if> "
            + " ORDER BY score DESC, created_at DESC, id DESC</script>")
    List<ApplyQueue> selectRanked(@Param("userId") Long userId,
                                  @Param("status") String status,
                                  @Param("batchId") String batchId);

    /** 顶部统计卡：各状态计数。 */
    @Select("SELECT status, COUNT(*) AS cnt FROM apply_queue WHERE user_id = #{userId} GROUP BY status")
    List<Map<String, Object>> countByStatus(@Param("userId") Long userId);

    /**
     * 24 小时去重：同用户同链接是否已经成功发过（§3 采集端也会挡一道，这里先挡）。
     *
     * <p>只认 SENT + sent_at，不认 APPROVED —— "通过了但还没发"不算骚扰。
     */
    @Select("SELECT * FROM apply_queue WHERE user_id = #{userId} AND job_url = #{jobUrl} "
            + "AND status = 'SENT' AND sent_at > DATE_SUB(NOW(), INTERVAL 24 HOUR) "
            + "ORDER BY sent_at DESC LIMIT 1")
    ApplyQueue findRecentSent(@Param("userId") Long userId, @Param("jobUrl") String jobUrl);

    /**
     * 采集端岗位能否对上我们库里的岗位（对上才回填 job_id，才能复用 T211 招呼语）。
     *
     * <p>只认标题精确相等；公司给了就一起卡，防止同名岗位串台。对不上就返回 null，
     * 队列里照常展示，只是招呼语走中性模板（零 AI 额度）。
     */
    @Select("SELECT id FROM job WHERE title = #{title} "
            + "AND (#{company} IS NULL OR #{company} = '' OR company_name = #{company}) "
            + "ORDER BY id LIMIT 1")
    Long findLocalJobId(@Param("title") String title, @Param("company") String company);

    /** 当前用户最近一份简历（只需要期望城市/薪资与 resumeId）。没简历时返回 null。 */
    @Select("SELECT id, user_id, full_name, email, phone, summary, expected_city, expected_salary "
            + "FROM resume WHERE user_id = #{userId} ORDER BY id DESC LIMIT 1")
    ResumeDTO selectLatestResumeByUserId(@Param("userId") Long userId);
}
