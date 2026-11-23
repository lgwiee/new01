package com.smartrecruit.match.service.impl;

import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.match.dto.DiagnoseResponse;
import com.smartrecruit.match.feign.JobFeignClient;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.mapper.ScoringDataMapper;
import com.smartrecruit.match.scoring.DiagnoseCalculator;
import com.smartrecruit.match.scoring.model.JobSkillRow;
import com.smartrecruit.match.scoring.model.ResumeSkillRow;
import com.smartrecruit.match.scoring.model.SkillFrequencyRow;
import com.smartrecruit.match.service.DiagnoseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 简历诊断的<b>装配层</b>（T211）：取数 → 交给 {@link DiagnoseCalculator} 算 → 原样返回。
 *
 * <p><b>为什么放在 match-service 而不是 resume-service</b>（工单明确要求）：
 * 简历技能、岗位技能这两侧的数据本来就都在 match-service 手里 ——
 * {@code ScoringDataMapper} 已经直读 {@code resume_skill} / {@code job_skill}，
 * {@code MatchScoringEngine} 的装配也全在这个服务里。放到 resume-service 就得
 * 反向 Feign 调 job-service 拿岗位技能，凭空多一条服务间调用，还会让"同一份技能清单"
 * 出现两个读法（一处按 {@code job_skill.id} 排、另一处按别的排），覆盖率迟早对不上。
 *
 * <p><b>容错口径</b>（与打分链路一致，但结论不同）：
 * <ul>
 *   <li>岗位技能读失败 / 为空 ⇒ 交给算子的 {@code no_job_skill} 分支，
 *       <b>不</b>退化成"没命中"（那会把数据缺口说成"你技能不够"）；</li>
 *   <li>简历技能读失败 ⇒ 同样降级为"简历无技能"（{@code coverage=0} + 提示完善技能），
 *       而不是 500 —— 用户看到的应该是一句"去补技能"，不是一次服务器错误。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DiagnoseServiceImpl implements DiagnoseService {

    private final ScoringDataMapper scoringDataMapper;

    private final JobFeignClient jobFeignClient;

    @Override
    public DiagnoseResponse diagnose(ResumeDTO resume, Long jobId) {
        if (resume == null) {
            // 契约防御：调用方必须先过 MatchController#resumeDenial。
            throw new IllegalArgumentException("简历不能为空");
        }
        JobDetailDTO job = getJob(jobId);
        if (job == null) {
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }

        List<JobSkillRow> jobSkills = loadJobSkills(jobId);
        List<ResumeSkillRow> resumeSkills = loadResumeSkills(resume.getId());
        Map<Long, Integer> frequency = loadFrequency(jobSkills, resumeSkills);

        DiagnoseResponse response = DiagnoseCalculator.compute(jobSkills, resumeSkills, frequency);
        log.info("简历诊断：resumeId={}, jobId={}, jobSkill={}, resumeSkill={}, coverage={}, reason={}",
                resume.getId(), jobId, jobSkills.size(), resumeSkills.size(),
                response.getCoverage(), response.getReason());
        return response;
    }

    private List<JobSkillRow> loadJobSkills(Long jobId) {
        if (jobId == null) {
            return Collections.emptyList();
        }
        try {
            List<JobSkillRow> rows = scoringDataMapper.selectJobSkills(jobId);
            return rows == null ? Collections.emptyList() : rows;
        } catch (Exception e) {
            log.warn("读取 job_skill 失败，本次诊断按「岗位无技能数据」处理：jobId={}", jobId, e);
            return Collections.emptyList();
        }
    }

    private List<ResumeSkillRow> loadResumeSkills(Long resumeId) {
        if (resumeId == null) {
            return Collections.emptyList();
        }
        try {
            List<ResumeSkillRow> rows = scoringDataMapper.selectResumeSkills(resumeId);
            return rows == null ? Collections.emptyList() : rows;
        } catch (Exception e) {
            log.warn("读取 resume_skill 失败，本次诊断按「简历无技能」处理：resumeId={}", resumeId, e);
            return Collections.emptyList();
        }
    }

    /**
     * 缺失技能的"全库出现频次"，只查缺失的那几个（一般 ≤ 20 个）。
     *
     * <p>没有缺失、或查询失败时返回空 Map —— 排序会退回 id 升序，
     * 覆盖率与命中/缺失集合完全不受影响（频次只参与排序，不参与计算）。
     */
    private Map<Long, Integer> loadFrequency(List<JobSkillRow> jobSkills, List<ResumeSkillRow> resumeSkills) {
        Set<Long> resumeSkillIds = new HashSet<>();
        for (ResumeSkillRow row : resumeSkills) {
            if (row != null && row.getSkillId() != null) {
                resumeSkillIds.add(row.getSkillId());
            }
        }
        List<Long> missingIds = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (JobSkillRow row : jobSkills) {
            if (row == null || row.getSkillId() == null) {
                continue;
            }
            if (!resumeSkillIds.contains(row.getSkillId()) && seen.add(row.getSkillId())) {
                missingIds.add(row.getSkillId());
            }
        }
        if (missingIds.isEmpty()) {
            return Collections.emptyMap();
        }
        try {
            List<SkillFrequencyRow> rows = scoringDataMapper.selectSkillFrequencies(missingIds);
            Map<Long, Integer> frequency = new HashMap<>();
            if (rows != null) {
                for (SkillFrequencyRow row : rows) {
                    if (row != null && row.getSkillId() != null && row.getCnt() != null) {
                        frequency.put(row.getSkillId(), row.getCnt());
                    }
                }
            }
            return frequency;
        } catch (Exception e) {
            log.warn("读取技能频次失败，缺失技能排序退回 id 升序：jobSkills={}", jobSkills.size(), e);
            return Collections.emptyMap();
        }
    }

    private JobDetailDTO getJob(Long jobId) {
        try {
            return jobFeignClient.getJobDetail(jobId).getData();
        } catch (Exception e) {
            log.error("获取职位失败: {}", jobId, e);
            return null;
        }
    }
}
