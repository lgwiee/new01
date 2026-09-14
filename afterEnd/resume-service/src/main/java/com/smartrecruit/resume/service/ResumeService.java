package com.smartrecruit.resume.service;

import com.smartrecruit.resume.dto.ParseStatusResponse;
import com.smartrecruit.resume.entity.Resume;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

public interface ResumeService {

    Long uploadResume(Long userId, MultipartFile file);

    ParseStatusResponse getParseStatus(Long resumeId);

    /**
     * 按 ID 取简历实体，供 match-service 经 Feign（GET /api/resume/{resumeId}）取简历做匹配打分。
     *
     * <p>此前 ResumeController 只有 {@code @DeleteMapping("/{resumeId}")}，
     * match-service 的 ResumeFeignClient 发的是 GET，落到同一个路径模板上
     * 会被 Spring 判为 405（"Request method 'GET' is not supported"），
     * 匹配功能因此恒报"简历不存在"。
     */
    Resume getResumeById(Long resumeId);

    List<Resume> getResumeList(Long userId);

    void deleteResume(Long resumeId);

    void parseResumeAsync(Long resumeId);

    /** 管理端：全部用户的简历，不按 userId 过滤。 */
    List<Resume> listAllResumes();

    /** 解析概况：总数、成功、失败、解析中。 */
    Map<String, Object> parseSummary();

    /** 最近 days 天每天的简历上传量。 */
    List<Map<String, Object>> parseStats(int days);
}