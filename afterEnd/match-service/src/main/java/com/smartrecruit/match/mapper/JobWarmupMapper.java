package com.smartrecruit.match.mapper;

import com.smartrecruit.match.feign.dto.JobDetailDTO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * T93 预热专用：只读取「在招岗位」(status=1)。
 *
 * <p>与 job-service 的 {@code GET /api/job/list} 内部固定的 {@code WHERE status = 1} 口径一致，
 * 保证预热跑的岗位集合 == 真实 {@code /recommend} 会打分的岗位集合，
 * 这样 JIT 热起来的正是用户第一次请求要重复计算的那些代码路径。
 *
 * <p>同样因为预热线程无 token、走不了 Feign，这里直查同源库；
 * 只取 JobDetailDTO 组装 JobProfile 要用的字段，技能维由
 * {@link com.smartrecruit.match.scoring.ScoringDataLoader#loadJobSkillsByJob()} 从 {@code job_skill} 现拉，
 * 不依赖本查询结果里的 skills 列。
 */
@Mapper
public interface JobWarmupMapper {

    /**
     * 全部在招岗位（status=1），按 id 升序。
     *
     * @return 在招岗位列表；库里无在招岗位时返回空列表（不会是 null）
     */
    @Select("SELECT id, source, source_url, title, company_name, city, salary_range, "
            + "experience_required, education_required, welfare, description "
            + "FROM job WHERE status = 1 ORDER BY id ASC")
    List<JobDetailDTO> onSaleJobs();
}
