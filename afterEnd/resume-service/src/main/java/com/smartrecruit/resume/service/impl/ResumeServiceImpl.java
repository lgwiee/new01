package com.smartrecruit.resume.service.impl;

import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.resume.dto.ParseStatusResponse;
import com.smartrecruit.resume.entity.Resume;
import com.smartrecruit.resume.mapper.ResumeMapper;
import com.smartrecruit.resume.service.ResumeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeServiceImpl implements ResumeService {

    private final ResumeMapper resumeMapper;

    private static final String UPLOAD_DIR = "./uploads/resumes/";

    @Override
    public Long uploadResume(Long userId, MultipartFile file) {
        try {
            Path uploadPath = Paths.get(UPLOAD_DIR);
            if (!Files.exists(uploadPath)) {
                Files.createDirectories(uploadPath);
            }

            String originalFileName = file.getOriginalFilename();
            String extension = "";
            if (originalFileName != null && originalFileName.contains(".")) {
                extension = originalFileName.substring(originalFileName.lastIndexOf("."));
            }

            String newFileName = UUID.randomUUID().toString() + extension;
            Path filePath = uploadPath.resolve(newFileName);
            Files.copy(file.getInputStream(), filePath);

            Resume resume = new Resume();
            resume.setUserId(userId);
            resume.setVersion(1);
            resume.setFileUrl(filePath.toString());
            resume.setParseStatus(0);
            resume.setCreatedAt(LocalDateTime.now());
            resume.setUpdatedAt(LocalDateTime.now());

            resumeMapper.insert(resume);

            parseResumeAsync(resume.getId());

            return resume.getId();
        } catch (IOException e) {
            log.error("文件上传失败：", e);
            throw new RuntimeException(ResultCode.RESUME_UPLOAD_ERROR.getMessage());
        }
    }

    @Override
    public ParseStatusResponse getParseStatus(Long resumeId) {
        Resume resume = resumeMapper.selectById(resumeId);
        if (resume == null) {
            throw new RuntimeException(ResultCode.RESUME_NOT_FOUND.getMessage());
        }

        ParseStatusResponse response = new ParseStatusResponse();
        response.setResumeId(resume.getId());
        response.setStatus(resume.getParseStatus());
        response.setStatusText(getStatusText(resume.getParseStatus()));
        response.setCreatedAt(resume.getCreatedAt());

        return response;
    }

    @Override
    public List<Resume> getResumeList(Long userId) {
        return resumeMapper.selectByUserId(userId);
    }

    @Override
    public void deleteResume(Long resumeId) {
        Resume resume = resumeMapper.selectById(resumeId);
        if (resume == null) {
            throw new RuntimeException(ResultCode.RESUME_NOT_FOUND.getMessage());
        }

        try {
            Path filePath = Paths.get(resume.getFileUrl());
            if (Files.exists(filePath)) {
                Files.delete(filePath);
            }
        } catch (IOException e) {
            log.warn("删除文件失败：", e);
        }

        resumeMapper.deleteById(resumeId);
    }

    @Async
    @Override
    public void parseResumeAsync(Long resumeId) {
        Resume resume = resumeMapper.selectById(resumeId);
        if (resume == null) {
            return;
        }

        try {
            resume.setParseStatus(0);
            resume.setUpdatedAt(LocalDateTime.now());
            resumeMapper.updateById(resume);

            mockParseResume(resume);

            resume.setParseStatus(1);
            resume.setUpdatedAt(LocalDateTime.now());
            resumeMapper.updateById(resume);

            log.info("简历解析完成：resumeId={}", resumeId);
        } catch (Exception e) {
            log.error("简历解析失败：", e);
            resume.setParseStatus(2);
            resume.setUpdatedAt(LocalDateTime.now());
            resumeMapper.updateById(resume);
        }
    }

    private void mockParseResume(Resume resume) {
        resume.setFullName("张三");
        resume.setEmail("zhangsan@example.com");
        resume.setPhone("13800138000");
        resume.setSummary("5年Java开发经验，熟悉Spring Boot、微服务架构");
        resume.setExpectedCity("北京");
        resume.setExpectedSalary("15K-25K");
    }

    private String getStatusText(Integer status) {
        return switch (status) {
            case 0 -> "解析中";
            case 1 -> "成功";
            case 2 -> "失败";
            default -> "未知";
        };
    }
}