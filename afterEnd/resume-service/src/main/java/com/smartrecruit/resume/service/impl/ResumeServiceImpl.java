package com.smartrecruit.resume.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.resume.dto.ParseStatusResponse;
import com.smartrecruit.resume.entity.Resume;
import com.smartrecruit.resume.mapper.ResumeMapper;
import com.smartrecruit.resume.service.ResumeParseService;
import com.smartrecruit.resume.service.ResumeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeServiceImpl implements ResumeService {

    private final ResumeMapper resumeMapper;
    private final ResumeParseService resumeParseService;

    private static final String UPLOAD_DIR = "./uploads/resumes/";

    @Override
    public Long uploadResume(Long userId, MultipartFile file) {
        // ── T68/§B-1 第 2 道防线 ──────────────────────────────────────
        // 断言放在**所有副作用之前**：一是别往磁盘写文件，二是更重要的 ——
        // 不能靠 DB 的 NOT NULL 去兜底。改前正是这个缺口让匿名请求一路走到了
        // `INSERT INTO resume`，并把原始 SQL 当成错误消息回了出去。
        //
        // 这里抛 IllegalArgumentException（GlobalExceptionHandler 映射为 400 + 原文），
        // 而不是伪造一个 401：项目对"未登录"的口径是**在 Controller / Filter 层返回 401**，
        // 让异常穿透到全局处理器只会得到 code=500（ResumeController 里对这一点有专门说明）。
        // 本类拿不到 HTTP 语义，所以它只负责一件事 —— **fail-closed，绝不落库**。
        if (userId == null) {
            throw new IllegalArgumentException("未登录：上传简历需要有效身份（userId 为空）");
        }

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
        // 失败原因持久化在 resume.error_message 里，前端可据此区分
        // "文件损坏" / "AI key 无效" / "网络超时"，不用再翻后端日志
        response.setErrorMessage(resume.getErrorMessage());
        response.setCreatedAt(resume.getCreatedAt());

        return response;
    }

    @Override
    public Resume getResumeById(Long resumeId) {
        Resume resume = resumeMapper.selectById(resumeId);
        if (resume == null) {
            throw new RuntimeException(ResultCode.RESUME_NOT_FOUND.getMessage());
        }
        return resume;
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

    /**
     * 交给独立的 ResumeParseService Bean 执行。
     *
     * <p>不能直接在本类里 @Async：uploadResume() 里 this.parseResumeAsync(...)
     * 是自调用，绕不过 AOP 代理，@Async 不生效，解析会同步阻塞上传接口。
     * （接了 DeepSeek 后一次解析十几秒，同步跑前端直接超时。）
     */
    @Override
    public void parseResumeAsync(Long resumeId) {
        resumeParseService.parseAsync(resumeId);
    }

    @Override
    public List<Resume> listAllResumes() {
        // 管理端要看全部用户的简历，这里不能带 user_id 过滤。
        // 按 id 兜底排序，避免同一秒创建的多份简历顺序随机。
        return resumeMapper.selectList(new LambdaQueryWrapper<Resume>()
                .orderByDesc(Resume::getCreatedAt)
                .orderByDesc(Resume::getId));
    }

    @Override
    public Map<String, Object> parseSummary() {
        return resumeMapper.parseSummary();
    }

    @Override
    public List<Map<String, Object>> parseStats(int days) {
        return resumeMapper.countByDate(Math.max(1, Math.min(days, 365)));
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