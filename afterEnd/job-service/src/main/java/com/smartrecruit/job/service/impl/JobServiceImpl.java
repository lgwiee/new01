package com.smartrecruit.job.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.job.dto.FilterOptionsResponse;
import com.smartrecruit.job.dto.JobDetailResponse;
import com.smartrecruit.job.dto.JobQueryRequest;
import com.smartrecruit.job.entity.Job;
import com.smartrecruit.job.entity.JobSkill;
import com.smartrecruit.job.mapper.JobMapper;
import com.smartrecruit.job.mapper.JobSkillMapper;
import com.smartrecruit.job.mapper.SkillTagMapper;
import com.smartrecruit.job.service.JobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Slf4j
@Service
@RequiredArgsConstructor
public class JobServiceImpl implements JobService {

    private final JobMapper jobMapper;
    private final JobSkillMapper jobSkillMapper;
    private final SkillTagMapper skillTagMapper;

    @Override
    public IPage<Job> searchJobs(JobQueryRequest request) {
        Page<Job> page = new Page<>(
                request.getPage() != null ? request.getPage() : 1,
                request.getSize() != null ? request.getSize() : 10
        );

        return jobMapper.searchJobs(
                page,
                request.getKeyword(),
                request.getCity(),
                request.getExperience(),
                request.getEducation()
        );
    }

    @Override
    public JobDetailResponse getJobDetail(Long jobId) {
        Job job = jobMapper.selectById(jobId);
        if (job == null) {
            throw new RuntimeException(ResultCode.JOB_NOT_FOUND.getMessage());
        }

        List<Long> skillIds = jobSkillMapper.selectSkillIdsByJobId(jobId);
        List<String> skills = skillIds.isEmpty() 
                ? Collections.emptyList() 
                : skillTagMapper.selectTagNamesByIds(skillIds);

        JobDetailResponse response = new JobDetailResponse();
        response.setId(job.getId());
        response.setSource(job.getSource());
        response.setSourceUrl(job.getSourceUrl());
        response.setTitle(job.getTitle());
        response.setCompanyName(job.getCompanyName());
        response.setCity(job.getCity());
        response.setSalaryRange(job.getSalaryRange());
        response.setExperienceRequired(job.getExperienceRequired());
        response.setEducationRequired(job.getEducationRequired());
        // 透传两个"列已建、数据待重采"的字段（现在恒为 null，理由见 Job 实体的注释）
        response.setIndustry(job.getIndustry());
        response.setCompanyScale(job.getCompanyScale());
        response.setWelfare(job.getWelfare());
        response.setDescription(job.getDescription());
        response.setPublishedAt(job.getPublishedAt());
        response.setSkills(skills);

        return response;
    }

    @Override
    public FilterOptionsResponse filterOptions() {
        FilterOptionsResponse options = new FilterOptionsResponse();
        // city 不能走 distinctColumnValues：job.city 是「城市+区县」拼值，
        // 直接 DISTINCT 会返回 19 个值，其中 16 个是区县（广州天河区/广州番禺区…），
        // 筛选项看着就臃肿。走专门的城市级抽取，见 JobMapper.selectCityLevels。
        options.setCity(jobMapper.selectCityLevels());
        options.setExperience(distinctColumnValues("experience_required"));
        options.setEducation(distinctColumnValues("education_required"));
        // 刻意**不**返回 salary_range 与 source，理由各有一条：
        //  - salary_range 有 35 个原值（10-11K、10-12K、10-13K·13薪…），
        //    是采集端抓下来的原始字符串，没做区间归并，摆给用户纯粹是噪声；
        //  - source 只有 1 个值（boss），等于没有可选择性。
        // 库里的这两列数据没删，将来把薪资归并成「10-15K / 15-20K / 20K 以上」这种
        // 档位之后，再加回筛选维度才是有意义的。
        return options;
    }

    /**
     * 取某列在「在招岗位」里的全部去重值，按字典序返回。
     *
     * <p>列名由本类内部以字面量传入，不接受任何外部输入，因此拼进 SELECT
     * 不存在注入风险——MyBatis-Plus 的 {@code select(String...)} 本身也不支持
     * 把列名参数化成占位符。
     *
     * <p>返回纯字符串数组而不是 {label, value} 对象：JobList.vue 是
     * {@code v-for="loc in filterOptions.city"} 后直接把元素当标签文字渲染的。
     */
    private List<String> distinctColumnValues(String column) {
        List<Object> values = jobMapper.selectObjs(new QueryWrapper<Job>()
                .select("DISTINCT " + column)
                .eq("status", 1)
                .isNotNull(column)
                .ne(column, "")
                .orderByAsc(column));

        return values.stream()
                .filter(Objects::nonNull)
                .map(String::valueOf)
                .filter(value -> !value.isBlank())
                .toList();
    }

    @Override
    public IPage<Job> adminList(JobQueryRequest request) {
        Page<Job> page = new Page<>(
                request.getPage() != null ? request.getPage() : 1,
                request.getSize() != null ? request.getSize() : 10
        );

        LambdaQueryWrapper<Job> wrapper = new LambdaQueryWrapper<>();

        String keyword = request.getKeyword();
        if (keyword != null && !keyword.isBlank()) {
            // 必须用 and(...) 把 OR 条件包成一组！
            // 直接 .like(title).or().like(company) 会和后面的 status 条件平级，
            // 拼出 "AND (status=1 AND title LIKE ? OR company LIKE ?)"，
            // 运算优先级导致 status 筛选**完全失效**——公司名命中的已下线职位也会被查出来。
            wrapper.and(w -> w.like(Job::getTitle, keyword)
                    .or().like(Job::getCompanyName, keyword));
        }
        if (request.getStatus() != null) {
            wrapper.eq(Job::getStatus, request.getStatus());
        }
        wrapper.orderByDesc(Job::getCreatedAt).orderByDesc(Job::getId);

        return jobMapper.selectPage(page, wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteJob(Long jobId) {
        Job job = jobMapper.selectById(jobId);
        if (job == null) {
            throw new RuntimeException(ResultCode.JOB_NOT_FOUND.getMessage());
        }

        // job_skill 上没有外键约束，必须在应用层保证不留下孤儿关联行，
        // 否则同一职位重新采集后，旧的 skill 关联会和新的叠在一起。
        jobSkillMapper.delete(new LambdaQueryWrapper<JobSkill>()
                .eq(JobSkill::getJobId, jobId));
        jobMapper.deleteById(jobId);

        log.info("岗位已删除：jobId={}, title={}", jobId, job.getTitle());
    }

    @Override
    public void updateStatus(Long jobId, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new IllegalArgumentException("职位状态只能是 0（下线）或 1（上线）");
        }
        if (jobMapper.selectById(jobId) == null) {
            throw new RuntimeException(ResultCode.JOB_NOT_FOUND.getMessage());
        }

        Job update = new Job();
        update.setId(jobId);
        update.setStatus(status);
        update.setUpdatedAt(LocalDateTime.now());
        jobMapper.updateById(update);
    }

    @Override
    public List<Map<String, Object>> typeDistribution() {
        return jobMapper.countByType();
    }

    @Override
    public Map<String, Object> crawlSummary() {
        return jobMapper.crawlSummary();
    }

    @Override
    public List<Map<String, Object>> crawlStats(int days) {
        // days 由前端传入，兜个底防止算出个离谱的区间
        return jobMapper.countByDate(Math.max(1, Math.min(days, 365)));
    }
}