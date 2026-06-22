package com.smartrecruit.match.service.impl;

import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.match.dto.MatchRequest;
import com.smartrecruit.match.dto.MatchResponse;
import com.smartrecruit.match.entity.MatchRecord;
import com.smartrecruit.match.feign.JobFeignClient;
import com.smartrecruit.match.feign.ResumeFeignClient;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.mapper.MatchRecordMapper;
import com.smartrecruit.match.service.MatchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class MatchServiceImpl implements MatchService {

    private final MatchRecordMapper matchRecordMapper;
    private final ResumeFeignClient resumeFeignClient;
    private final JobFeignClient jobFeignClient;

    @Override
    public MatchResponse calculateMatch(MatchRequest request) {
        // 获取简历信息
        ResumeDTO resume = getResume(request.getResumeId());
        if (resume == null) {
            throw new RuntimeException(ResultCode.RESUME_NOT_FOUND.getMessage());
        }

        // 获取职位信息
        JobDetailDTO job = getJob(request.getJobId());
        if (job == null) {
            throw new RuntimeException(ResultCode.JOB_NOT_FOUND.getMessage());
        }

        // 计算匹配分数（简化版：基于城市、薪资、经验等）
        BigDecimal score = calculateScore(resume, job);

        MatchResponse response = new MatchResponse();
        response.setMatchScore(score);
        response.setScoreDetail(buildScoreDetail(resume, job, score));

        return response;
    }

    @Override
    public MatchResponse saveOrUpdateMatch(MatchRequest request) {
        // 检查是否已存在匹配记录
        MatchRecord existRecord = matchRecordMapper.selectByUserAndJob(
                request.getUserId(), request.getJobId());

        if (existRecord != null) {
            // 更新
            MatchResponse calcResult = calculateMatch(request);
            existRecord.setMatchScore(calcResult.getMatchScore());
            existRecord.setScoreDetail(calcResult.getScoreDetail());
            matchRecordMapper.updateById(existRecord);
            return convertToResponse(existRecord);
        }

        // 新建
        MatchResponse calcResult = calculateMatch(request);
        MatchRecord record = new MatchRecord();
        record.setUserId(request.getUserId());
        record.setResumeId(request.getResumeId());
        record.setJobId(request.getJobId());
        record.setMatchScore(calcResult.getMatchScore());
        record.setScoreDetail(calcResult.getScoreDetail());
        record.setIsFavorite(0);
        record.setIsIgnored(0);
        matchRecordMapper.insert(record);

        return convertToResponse(record);
    }

    @Override
    public List<MatchRecord> getUserMatches(Long userId) {
        return matchRecordMapper.selectByUserId(userId);
    }

    @Override
    public MatchRecord getMatchDetail(Long matchId) {
        return matchRecordMapper.selectById(matchId);
    }

    @Override
    public void toggleFavorite(Long matchId) {
        MatchRecord record = matchRecordMapper.selectById(matchId);
        if (record != null) {
            record.setIsFavorite(record.getIsFavorite() == 1 ? 0 : 1);
            matchRecordMapper.updateById(record);
        }
    }

    @Override
    public void toggleIgnore(Long matchId) {
        MatchRecord record = matchRecordMapper.selectById(matchId);
        if (record != null) {
            record.setIsIgnored(record.getIsIgnored() == 1 ? 0 : 1);
            matchRecordMapper.updateById(record);
        }
    }

    private ResumeDTO getResume(Long resumeId) {
        try {
            return resumeFeignClient.getResumeById(resumeId).getData();
        } catch (Exception e) {
            log.error("获取简历失败: {}", resumeId, e);
            return null;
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

    private BigDecimal calculateScore(ResumeDTO resume, JobDetailDTO job) {
        // 简化匹配算法，可根据实际需求调整
        double score = 50.0;

        // 城市匹配
        if (resume.getExpectedCity() != null && job.getCity() != null) {
            if (resume.getExpectedCity().equals(job.getCity())) {
                score += 15.0;
            }
        }

        // 薪资匹配（简单对比）
        if (resume.getExpectedSalary() != null && job.getSalaryRange() != null) {
            score += 15.0;
        }

        // 技能匹配（需要扩展，这里简化处理）
        if (resume.getSummary() != null && job.getDescription() != null) {
            // 简单的关键词匹配
            String resumeText = resume.getSummary().toLowerCase();
            String jobText = job.getDescription().toLowerCase();
            String[] keywords = {"java", "python", "spring", "mysql", "redis"};
            int matchCount = 0;
            for (String keyword : keywords) {
                if (resumeText.contains(keyword) && jobText.contains(keyword)) {
                    matchCount++;
                }
            }
            score += matchCount * 5.0;
        }

        // 限制分数范围 0-100
        score = Math.max(0, Math.min(100, score));

        return BigDecimal.valueOf(score).setScale(2, RoundingMode.HALF_UP);
    }

    private String buildScoreDetail(ResumeDTO resume, JobDetailDTO job, BigDecimal score) {
        Map<String, Object> detail = new HashMap<>();
        detail.put("resumeName", resume.getFullName());
        detail.put("jobTitle", job.getTitle());
        detail.put("companyName", job.getCompanyName());
        detail.put("cityMatch", Objects.equals(resume.getExpectedCity(), job.getCity()));
        detail.put("calculatedAt", new Date());
        return JSON.toJSONString(detail);
    }

    private MatchResponse convertToResponse(MatchRecord record) {
        MatchResponse response = new MatchResponse();
        response.setId(record.getId());
        response.setUserId(record.getUserId());
        response.setResumeId(record.getResumeId());
        response.setJobId(record.getJobId());
        response.setMatchScore(record.getMatchScore());
        response.setScoreDetail(record.getScoreDetail());
        response.setIsFavorite(record.getIsFavorite());
        response.setIsIgnored(record.getIsIgnored());
        return response;
    }
}
