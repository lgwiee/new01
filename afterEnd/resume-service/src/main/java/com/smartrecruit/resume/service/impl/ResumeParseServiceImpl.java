package com.smartrecruit.resume.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.smartrecruit.resume.client.DeepSeekClient;
import com.smartrecruit.resume.dto.AiResumeParseResult;
import com.smartrecruit.resume.entity.Resume;
import com.smartrecruit.resume.entity.ResumeEducation;
import com.smartrecruit.resume.entity.ResumeSkill;
import com.smartrecruit.resume.entity.ResumeWorkExperience;
import com.smartrecruit.resume.entity.SkillTag;
import com.smartrecruit.resume.mapper.ResumeEducationMapper;
import com.smartrecruit.resume.mapper.ResumeMapper;
import com.smartrecruit.resume.mapper.ResumeSkillMapper;
import com.smartrecruit.resume.mapper.ResumeWorkExperienceMapper;
import com.smartrecruit.resume.mapper.SkillTagMapper;
import com.smartrecruit.resume.service.ResumeParseService;
import com.smartrecruit.resume.util.ResumeParsePrompt;
import com.smartrecruit.resume.util.ResumeTextExtractor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 真实简历解析：提取文件正文 -> 调 DeepSeek 结构化 -> 落 resume / resume_education
 * / resume_work_experience / resume_skill 四张表。
 *
 * <p>原来这里是 mockParseResume()，写死"张三 / 13800138000 / 北京"，
 * 连上传的文件都没读——fileUrl 存了但没用。现在全部换成真实链路。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeParseServiceImpl implements ResumeParseService {

    /** 简历来源的技能写入 skill_tag 时用这个分类，和采集侧的 "boss" 区分开 */
    private static final String SKILL_CATEGORY = "resume";

    private final ResumeMapper resumeMapper;
    private final ResumeEducationMapper resumeEducationMapper;
    private final ResumeWorkExperienceMapper resumeWorkExperienceMapper;
    private final ResumeSkillMapper resumeSkillMapper;
    private final SkillTagMapper skillTagMapper;
    private final ResumeTextExtractor textExtractor;
    private final DeepSeekClient deepSeekClient;

    @Value("${ai.api.api-key:}")
    private String apiKey;

    @Async
    @Override
    public void parseAsync(Long resumeId) {
        Resume resume = resumeMapper.selectById(resumeId);
        if (resume == null) {
            return;
        }

        try {
            updateParseState(resume, 0, null);

            if (apiKey == null || apiKey.isBlank()) {
                throw new IllegalStateException("未配置 ai.api.api-key，无法调用 DeepSeek 解析");
            }

            String text = extractText(resume);
            log.info("简历正文提取完成：resumeId={}, 长度={}", resumeId, text.length());

            AiResumeParseResult parsed = deepSeekClient.parse(ResumeParsePrompt.SYSTEM_PROMPT, text, apiKey);
            log.info("AI 解析完成：resumeId={}, 姓名={}, 技能{}个, 教育{}条, 工作{}条",
                    resumeId, parsed.getFullName(),
                    size(parsed.getSkills()), size(parsed.getEducations()), size(parsed.getWorkExperiences()));

            fillBasicInfo(resume, parsed);
            resumeMapper.updateById(resume);

            replaceEducations(resume.getId(), parsed.getEducations());
            replaceWorkExperiences(resume.getId(), parsed.getWorkExperiences());
            replaceSkills(resume.getId(), parsed.getSkills());

            updateParseState(resume, 1, null);
            log.info("简历解析成功并落库：resumeId={}", resumeId);
        } catch (Exception e) {
            log.error("简历解析失败：resumeId=" + resumeId, e);
            updateParseState(resume, 2, describeError(e));
        }
    }

    private String extractText(Resume resume) {
        if (resume.getFileUrl() == null || resume.getFileUrl().isBlank()) {
            throw new IllegalStateException("简历缺少文件路径，无法解析");
        }
        return textExtractor.extract(Path.of(resume.getFileUrl()));
    }

    /**
     * 更新解析状态与失败原因。
     *
     * <p>不能用 updateById：MyBatis-Plus 默认的字段策略是 NOT_NULL，
     * 也就是 null 字段直接不进 SET 子句——想把 error_message 从"有值"改回 NULL
     * （重试成功时）就清不掉。所以这里显式用 UpdateWrapper 的 .set() 强制写入。
     */
    private void updateParseState(Resume resume, int status, String errorMessage) {
        LocalDateTime now = LocalDateTime.now();
        resume.setParseStatus(status);
        resume.setErrorMessage(errorMessage);
        resume.setUpdatedAt(now);

        resumeMapper.update(null, new LambdaUpdateWrapper<Resume>()
                .eq(Resume::getId, resume.getId())
                .set(Resume::getParseStatus, status)
                .set(Resume::getErrorMessage, errorMessage)
                .set(Resume::getUpdatedAt, now));
    }

    /**
     * 把异常翻译成前端能看懂的失败原因。
     *
     * <p>实测发现：401 等错误 Spring 抛的异常里响应体可能是空的
     * （HttpClientErrorException 的 message 直接是 "[no body]"），
     * 这时如果无脑拼 body，会得到 "AI 接口返回 HTTP 401，" 这种带悬挂逗号的怪消息。
     * 所以：body 有内容才拼，没有就按状态码给一句人话提示。
     */
    private String describeError(Exception e) {
        String detail;
        if (e instanceof RestClientResponseException httpEx) {
            int code = httpEx.getStatusCode().value();
            detail = "AI 接口返回 HTTP " + code;
            String body = abbreviate(httpEx.getResponseBodyAsString(), 300);
            detail += body.isBlank() ? "（" + hint(code) + "）" : "：" + body;
        } else if (e instanceof ResourceAccessException) {
            detail = "连接 AI 接口超时或网络不可达：" + e.getMessage();
        } else {
            detail = e.getMessage() != null && !e.getMessage().isBlank()
                    ? e.getMessage()
                    : e.getClass().getSimpleName();
        }
        // error_message 是 varchar(500)，必须截断，否则"写失败原因"这一步自己又炸了
        return truncate(detail, 500);
    }

    /** 按状态码给一句可操作的提示，免得前端只看到一串数字 */
    private String hint(int statusCode) {
        return switch (statusCode) {
            case 401 -> "API Key 无效或已过期，请检查 ai.api.api-key";
            case 402 -> "账户余额不足";
            case 403 -> "无权访问该模型，请确认账号已开通";
            case 429 -> "请求过于频繁，已触发限流，请稍后重试";
            default -> statusCode >= 500 ? "AI 服务端异常，请稍后重试" : "请求被拒绝";
        };
    }

    private String abbreviate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        String s = value.replaceAll("\\s+", " ").trim();
        return s.length() <= maxLength ? s : s.substring(0, maxLength) + "...";
    }

    /** 基本信息落 resume 主表。各字段按数据库列宽截断，见 truncate() 注释。 */
    private void fillBasicInfo(Resume resume, AiResumeParseResult parsed) {
        resume.setFullName(truncate(parsed.getFullName(), 20));
        resume.setEmail(truncate(parsed.getEmail(), 50));
        resume.setPhone(normalizePhone(parsed.getPhone()));
        resume.setSummary(blankToNull(parsed.getSummary()));
        resume.setExpectedCity(truncate(parsed.getExpectedCity(), 20));
        resume.setExpectedSalary(truncate(parsed.getExpectedSalary(), 20));
    }

    private void replaceEducations(Long resumeId, List<AiResumeParseResult.Education> list) {
        resumeEducationMapper.delete(new LambdaQueryWrapper<ResumeEducation>()
                .eq(ResumeEducation::getResumeId, resumeId));
        if (list == null) {
            return;
        }
        for (AiResumeParseResult.Education e : list) {
            if (e == null || isAllBlank(e.getSchoolName(), e.getMajor())) {
                continue;
            }
            ResumeEducation entity = new ResumeEducation();
            entity.setResumeId(resumeId);
            entity.setSchoolName(truncate(e.getSchoolName(), 50));
            entity.setDegree(truncate(e.getDegree(), 20));
            entity.setMajor(truncate(e.getMajor(), 30));
            entity.setDuration(truncate(e.getDuration(), 30));
            entity.setDescription(blankToNull(e.getDescription()));
            resumeEducationMapper.insert(entity);
        }
    }

    private void replaceWorkExperiences(Long resumeId, List<AiResumeParseResult.WorkExperience> list) {
        resumeWorkExperienceMapper.delete(new LambdaQueryWrapper<ResumeWorkExperience>()
                .eq(ResumeWorkExperience::getResumeId, resumeId));
        if (list == null) {
            return;
        }
        for (AiResumeParseResult.WorkExperience w : list) {
            if (w == null || isAllBlank(w.getCompanyName(), w.getPosition())) {
                continue;
            }
            ResumeWorkExperience entity = new ResumeWorkExperience();
            entity.setResumeId(resumeId);
            entity.setCompanyName(truncate(w.getCompanyName(), 50));
            entity.setPosition(truncate(w.getPosition(), 50));
            entity.setDuration(truncate(w.getDuration(), 30));
            entity.setDescription(blankToNull(w.getDescription()));
            resumeWorkExperienceMapper.insert(entity);
        }
    }

    /**
     * 技能落库：技能名先进 skill_tag 拿 id，再写 resume_skill 关联。
     * 两处都要去重：skill_tag.uk_tag_name、resume_skill.uk_resume_skill。
     */
    /**
     * 技能落库：技能名先进 skill_tag 拿 id，再写 resume_skill 关联。
     *
     * <p><b>必须按 skill_id 去重，不能只按名称去重</b>：skill_tag 的排序规则是
     * utf8mb4_0900_ai_ci（大小写不敏感），"AI" 和 "ai" 是两个不同的字符串，
     * 但 SELECT tag_name='ai' 会命中已存在的 'AI'，最终解析出同一个 skill_id，
     * 再插 resume_skill 就撞 uk_resume_skill。
     * 这个坑在 job-service 的 saveSkills 里已经实际触发过（Duplicate entry '45-65'），
     * 这里同步改成按 id 去重。
     */
    private void replaceSkills(Long resumeId, List<String> skills) {
        resumeSkillMapper.delete(new LambdaQueryWrapper<ResumeSkill>()
                .eq(ResumeSkill::getResumeId, resumeId));
        if (skills == null || skills.isEmpty()) {
            return;
        }

        // LinkedHashSet：按 id 去重 + 保持简历里的原始顺序
        Set<Long> uniqueSkillIds = new LinkedHashSet<>();
        for (String s : skills) {
            String name = normalizeSkill(s);
            if (name != null) {
                uniqueSkillIds.add(resolveSkillId(name));
            }
        }

        for (Long skillId : uniqueSkillIds) {
            ResumeSkill rs = new ResumeSkill();
            rs.setResumeId(resumeId);
            rs.setSkillId(skillId);
            try {
                resumeSkillMapper.insert(rs);
            } catch (DuplicateKeyException ignored) {
                // 兜底：理论上按 id 去重后不会再撞，留着防御并发写
            }
        }
    }

    /**
     * 查 skill_tag，没有就插一条再返回 id。
     * 并发下可能撞唯一索引，捕获后重新查一次即可。
     */
    private Long resolveSkillId(String tagName) {
        LambdaQueryWrapper<SkillTag> query = new LambdaQueryWrapper<SkillTag>()
                .eq(SkillTag::getTagName, tagName);
        SkillTag exist = skillTagMapper.selectOne(query);
        if (exist != null) {
            return exist.getId();
        }

        SkillTag tag = new SkillTag();
        tag.setTagName(tagName);
        tag.setCategory(SKILL_CATEGORY);
        try {
            skillTagMapper.insert(tag);
            return tag.getId();
        } catch (DuplicateKeyException e) {
            SkillTag again = skillTagMapper.selectOne(query);
            if (again != null) {
                return again.getId();
            }
            throw e;
        }
    }

    /**
     * 按列宽截断。
     *
     * <p>踩过的坑（和 job-service 一样）：MySQL 严格模式下超长直接报
     * Data too long for column，整条 insert 失败。AI 返回长度不可控，
     * 所以所有 varchar 字段入库前必须按 information_schema 里的列宽截一遍。
     */
    private String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        String s = value.trim();
        return s.length() <= maxLength ? s : s.substring(0, maxLength);
    }

    /**
     * 手机号规整：只留数字，超过 11 位取后 11 位（去掉 +86 前缀）。
     * resume.phone 是 varchar(11)，模型经常给 "+86 138 0013 8000"。
     */
    private String normalizePhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        String digits = phone.replaceAll("\\D", "");
        if (digits.isEmpty()) {
            return null;
        }
        return digits.length() > 11 ? digits.substring(digits.length() - 11) : digits;
    }

    /** 技能名规整：去空白、去尾部标点、限长 30（skill_tag.tag_name 列宽） */
    private String normalizeSkill(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim()
                .replaceAll("^[\\s、,，.。:：;；\\-]+", "")
                .replaceAll("[\\s、,，.。:：;；\\-]+$", "");
        if (s.isBlank()) {
            return null;
        }
        return s.length() <= 30 ? s : s.substring(0, 30);
    }

    private String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private boolean isAllBlank(String... values) {
        if (values == null) {
            return true;
        }
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return false;
            }
        }
        return true;
    }

    private int size(List<?> list) {
        return list == null ? 0 : list.size();
    }
}
