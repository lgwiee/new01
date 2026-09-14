package com.smartrecruit.resume.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.resume.dto.ParseStatusResponse;
import com.smartrecruit.resume.entity.Resume;
import com.smartrecruit.resume.service.ResumeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Slf4j
@RestController
@RequestMapping("/api/resume")
@RequiredArgsConstructor
public class ResumeController {

    private final ResumeService resumeService;

    @PostMapping("/upload")
    public Result<Map<String, Long>> uploadResume(@RequestParam("file") MultipartFile file, HttpServletRequest request) {
        String token = request.getHeader(JwtUtils.HEADER_NAME);
        if (token != null && token.startsWith(JwtUtils.TOKEN_PREFIX)) {
            token = token.substring(JwtUtils.TOKEN_PREFIX.length());
        }

        Long userId = JwtUtils.getUserId(token);
        Long resumeId = resumeService.uploadResume(userId, file);

        Map<String, Long> result = new HashMap<>();
        result.put("resumeId", resumeId);
        return Result.success(result);
    }

    /**
     * 触发（重新）解析一份简历。
     *
     * <p>对应前端 {@code api/resume.js} 里的 parseResume(id) —— 这是 P0 第 9 个
     * "前端定义了、后端不存在"的接口：解析服务 {@code ResumeParseService}
     * 和状态查询 {@code /status/{resumeId}} 早就有了，唯独缺这个触发入口。
     *
     * <p>立刻返回、解析在 {@code @Async} 线程池里跑：一次解析要调 DeepSeek，
     * 十几秒起步，同步跑会让浏览器直接超时。前端拿到 200 后轮询
     * {@code /status/{resumeId}} 看进度即可。
     *
     * <p>必须校验归属：不校验的话，任何人拿一个自增的 resumeId 就能触发
     * 别人的简历解析，白白消耗平台的 AI 额度。
     */
    @PostMapping("/{resumeId}/parse")
    public Result<Void> parseResume(@PathVariable Long resumeId, HttpServletRequest request) {
        Long userId = extractUserId(request);

        Resume resume = resumeService.getResumeById(resumeId);
        if (resume == null) {
            throw new RuntimeException(ResultCode.RESUME_NOT_FOUND.getMessage());
        }
        if (!Objects.equals(resume.getUserId(), userId)) {
            throw new RuntimeException(ResultCode.FORBIDDEN.getMessage());
        }

        resumeService.parseResumeAsync(resumeId);
        log.info("已提交简历解析任务：resumeId={}, userId={}", resumeId, userId);
        return Result.success();
    }

    /** 从 Authorization 头解析当前登录用户 ID，取不到就抛 401。 */
    private Long extractUserId(HttpServletRequest request) {
        String token = request.getHeader(JwtUtils.HEADER_NAME);
        if (token != null && token.startsWith(JwtUtils.TOKEN_PREFIX)) {
            token = token.substring(JwtUtils.TOKEN_PREFIX.length());
        }
        Long userId = JwtUtils.getUserId(token);
        if (userId == null) {
            throw new RuntimeException(ResultCode.UNAUTHORIZED.getMessage());
        }
        return userId;
    }

    @GetMapping("/status/{resumeId}")
    public Result<ParseStatusResponse> getParseStatus(@PathVariable Long resumeId) {
        ParseStatusResponse status = resumeService.getParseStatus(resumeId);
        return Result.success(status);
    }

    /**
     * 按 ID 取单份简历。match-service 的 ResumeFeignClient 走的就是这个 GET。
     *
     * <p>注意顺序无关：Spring 按「路径 + method」匹配，这里补上 GET 之后，
     * 下面的 @DeleteMapping("/{resumeId}") 不再吞掉 GET 请求（原先会 405）。
     */
    @GetMapping("/{resumeId}")
    public Result<Resume> getResumeById(@PathVariable Long resumeId) {
        return Result.success(resumeService.getResumeById(resumeId));
    }

    @GetMapping("/list")
    public Result<List<Resume>> getResumeList(HttpServletRequest request) {
        String token = request.getHeader(JwtUtils.HEADER_NAME);
        if (token != null && token.startsWith(JwtUtils.TOKEN_PREFIX)) {
            token = token.substring(JwtUtils.TOKEN_PREFIX.length());
        }

        Long userId = JwtUtils.getUserId(token);
        List<Resume> resumes = resumeService.getResumeList(userId);
        return Result.success(resumes);
    }

    @DeleteMapping("/{resumeId}")
    public Result<Void> deleteResume(@PathVariable Long resumeId) {
        resumeService.deleteResume(resumeId);
        return Result.success();
    }

    // ==================== 管理端 ====================

    /** 全部用户的简历（管理端列表用，不按 userId 过滤） */
    @GetMapping("/admin/list")
    public Result<List<Resume>> adminList() {
        return Result.success(resumeService.listAllResumes());
    }

    /** 解析概况：总数、成功、失败、解析中 */
    @GetMapping("/parse-summary")
    public Result<Map<String, Object>> parseSummary() {
        return Result.success(resumeService.parseSummary());
    }

    /** 最近 N 天每日上传量，供大盘趋势图使用 */
    @GetMapping("/parse-stats")
    public Result<List<Map<String, Object>>> parseStats(@RequestParam(defaultValue = "7") Integer days) {
        return Result.success(resumeService.parseStats(days == null ? 7 : days));
    }
}