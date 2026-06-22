package com.smartrecruit.resume.controller;

import com.smartrecruit.common.result.Result;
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

    @GetMapping("/status/{resumeId}")
    public Result<ParseStatusResponse> getParseStatus(@PathVariable Long resumeId) {
        ParseStatusResponse status = resumeService.getParseStatus(resumeId);
        return Result.success(status);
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
}