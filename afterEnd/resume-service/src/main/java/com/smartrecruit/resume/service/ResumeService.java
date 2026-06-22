package com.smartrecruit.resume.service;

import com.smartrecruit.resume.dto.ParseStatusResponse;
import com.smartrecruit.resume.entity.Resume;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

public interface ResumeService {

    Long uploadResume(Long userId, MultipartFile file);

    ParseStatusResponse getParseStatus(Long resumeId);

    List<Resume> getResumeList(Long userId);

    void deleteResume(Long resumeId);

    void parseResumeAsync(Long resumeId);
}