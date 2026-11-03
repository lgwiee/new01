package com.smartrecruit.resume.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.smartrecruit.resume.client.DeepSeekClient;
import com.smartrecruit.resume.config.ResumeParseProperties;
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
import com.smartrecruit.resume.util.ResumeErrorCodes;
import com.smartrecruit.resume.util.ResumeParsePrompt;
import com.smartrecruit.resume.util.ResumeStructureGate;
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

    /**
     * 判"正文提不出来"的阈值：去掉所有空白字符后的字数下限（T105）。
     *
     * <p>20 是非常保守的值 —— 一页正常简历三百字起步。刻意压这么低，是因为
     * <b>误杀比漏判更糟</b>：把一份真简历判成"不是简历"，用户只能反复重传。
     * 所以只有"几乎一个字都没有"才走这条路，其它情况一律交给模型去判断。
     */
    private static final int MIN_TEXT_CHARS = 20;

    /** 正文为空/过短时的提示（{"码|文本"} 里那段"文本"）。 */
    private static final String NOT_RESUME_BY_TEXT =
            "没有从文件里读到可用的文字内容（可能是纯图片、扫描件没识别出来，或者文件本身没有简历内容）。"
                    + "请上传 PDF/Word 格式的简历，或手动填写。";

    /** 有字但没有任何简历要素时的提示。 */
    private static final String NOT_RESUME_BY_FIELDS =
            "没有识别到姓名、联系方式、教育或工作经历。请上传 PDF/Word 格式的简历，或手动填写。";

    private final ResumeMapper resumeMapper;
    private final ResumeEducationMapper resumeEducationMapper;
    private final ResumeWorkExperienceMapper resumeWorkExperienceMapper;
    private final ResumeSkillMapper resumeSkillMapper;
    private final SkillTagMapper skillTagMapper;
    private final ResumeTextExtractor textExtractor;
    private final DeepSeekClient deepSeekClient;
    /** T167 结构门的开关与阈值（{@code resume.parse.*}）。 */
    private final ResumeParseProperties parseProperties;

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

            // ── T106：先取正文、先判"有没有字"，再管 Key ──────────────────
            // 顺序是刻意的。改前三步是「查 Key → 取正文 → 判空」，于是**没配 Key 时**
            // 一份"根本不是简历"的 txt 会先撞上 Key 检查，用户拿到的是
            // 「未配置 ai.api.api-key，无法调用 DeepSeek 解析」—— 既把内部配置项名
            // 抖给了前端，又完全没说到点子上（真正的问题是文件里没简历内容）。
            // 现在把两步纯本地、零成本的判断提到最前面：判定为非简历就直接返回，
            // 压根不碰 Key，也永远不会有计费调用。
            String text = extractText(resume);
            log.info("简历正文提取完成：resumeId={}, 长度={}", resumeId, text.length());

            // ── T105 闸门一 · 正文都提不出来 ────────────────────────────
            // 位置刻意在 deepSeekClient.parse 之前：一次解析 = 一次**真实付费**调用，
            // 而"文件里压根没字"这件事本地就能判。改前这种文件会被照常送去模型，
            // 模型回一堆空字段，落库后 parse_status=1（"成功"）—— 于是列表里多出一条
            // 没有姓名没有经历的"简历"，用户完全不知道发生了什么。
            if (isBlankText(text)) {
                log.warn("简历正文过短，判定为非简历：resumeId={}, 去空白后 {} 字",
                        resumeId, compactLength(text));
                rejectNotResume(resume, NOT_RESUME_BY_TEXT);
                return;
            }

            // ── T167 结构门 · 本地判"像不像简历" ──────────────────────
            // 位置同样在 deepSeekClient.parse 之前，且**在 Key 检查之前** —— 一份合同
            // 不该因为"没配 key"就给用户一句"服务暂不可用"，也不该被送去模型烧一次钱。
            // 判定条件是四条同时成立（身份线索 + 经历线索 + 段落类别数 + 字数），
            // 明细与阈值说明见 ResumeStructureGate / ResumeParseProperties。
            //
            // 开关 resume.parse.structure-gate.enabled=false 时整段跳过 = 退回 T167 之前
            // 只有两道老门的行为（线上真出误杀时的紧急回滚路径）。
            if (parseProperties.getStructureGate().isEnabled()) {
                ResumeStructureGate.Result gate = ResumeStructureGate.evaluate(
                        text, parseProperties.getMinChars(), parseProperties.getMinSectionHits());
                if (!gate.resume()) {
                    // 结构化原因进日志（哪条没满足一目了然），通俗原因进库给用户看
                    log.warn("简历结构门拒绝：resumeId={}, 字数={}, 身份线索={}, 经历线索={}, "
                                    + "段落命中={}{}, 未满足={}, 阈值(minChars={}, minSectionHits={})",
                            resumeId, gate.compactChars(), gate.identityHit(), gate.experienceHit(),
                            gate.sectionHits(), gate.sectionNames(), gate.missingText(),
                            gate.requiredChars(), gate.requiredSections());
                    rejectNotResume(resume, gate.reasonText());
                    return;
                }
                log.info("简历结构门通过：resumeId={}, 字数={}, 段落命中={}{}",
                        resumeId, gate.compactChars(), gate.sectionHits(), gate.sectionNames());
            } else {
                log.info("简历结构门已关闭（resume.parse.structure-gate.enabled=false），"
                        + "按旧行为继续：resumeId={}", resumeId);
            }

            // ── T106：到这里才检查 Key ────────────────────────────────
            // 文案是给用户看的，说"服务暂不可用"就够；具体缺哪个配置项
            // （ai.api.api-key）只进日志 —— 前端拿到配置项名既没用，也算泄露内部信息。
            // parse_status 仍是 2（失败），错误码没变，只是措辞换了。
            if (apiKey == null || apiKey.isBlank()) {
                log.error("简历解析服务不可用：未配置 ai.api.api-key，无法调用 DeepSeek。resumeId={}",
                        resumeId);
                throw new IllegalStateException("简历解析服务暂不可用，请稍后重试");
            }

            AiResumeParseResult parsed = deepSeekClient.parse(ResumeParsePrompt.SYSTEM_PROMPT, text, apiKey);
            log.info("AI 解析完成：resumeId={}, isResume={}, documentType={}, 姓名={}, 技能{}个, 教育{}条, 工作{}条",
                    resumeId, parsed.resumeFlagOrTrue(), parsed.documentTypeOrDefault(), parsed.getFullName(),
                    size(parsed.getSkills()), size(parsed.getEducations()), size(parsed.getWorkExperiences()));

            // ── T167 模型侧 · 模型自己说"这不是简历" ────────────────────
            // 本地结构门只是"像不像"的粗筛，真正的语义判断在模型这边：合同和简历
            // 都可能出现姓名+电话，只有读过全文才知道哪个是"求职资历"。
            // 提示词已要求 isResume=false 时把字段全清空，这里**不再兜一层**
            // "有字段就当简历" —— 那等于把模型的判定作废，又退回"凑出半条简历"。
            if (!parsed.resumeFlagOrTrue()) {
                log.warn("模型判定非简历：resumeId={}, documentType={}, rejectReason={}",
                        resumeId, parsed.documentTypeOrDefault(), abbreviate(parsed.getRejectReason(), 80));
                rejectNotResume(resume, notResumeByModel(parsed));
                return;
            }

            // ── T105 闸门二 · 有字，但一个简历要素都没有 ────────────────
            // 典型场景：传了一张 logo 图/合同截图/随便一段 txt。OCR 出了字，模型也答了，
            // 但姓名、联系方式、教育、工作、技能全是空。这种**不写库**：
            // 写进去只会得到一条谁都看不懂的空简历，还会进匹配池（匹配只认 parse_status=1）。
            if (!hasAnyResumeContent(parsed)) {
                log.warn("解析结果无任何简历要素，判定为非简历：resumeId={}", resumeId);
                rejectNotResume(resume, NOT_RESUME_BY_FIELDS);
                return;
            }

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

    // ==================== T167：非简历的统一拒绝出口 ====================

    /**
     * 判非简历的**唯一出口**。
     *
     * <p>四个调用点（正文太短 / 结构门拒 / 模型判非简历 / 闸门二全空）都走这里，
     * 保证三件事只在一个地方定义：
     * <ol>
     *   <li>{@code parse_status = 2}，<b>不写任何字段</b> —— 不许退化成"写半条简历"；</li>
     *   <li>错误码固定 {@code RESUME_NOT_RECOGNIZED}，前端据此显示"未识别 · 不是简历"
     *       并给出「重新上传」；</li>
     *   <li>原因按 {@code error_message} 的列宽（varchar(500)）截断 ——
     *       "写失败原因"这一步自己炸掉，比没写原因更糟。</li>
     * </ol>
     */
    private void rejectNotResume(Resume resume, String reason) {
        updateParseState(resume, 2,
                truncate(ResumeErrorCodes.wrap(ResumeErrorCodes.NOT_RECOGNIZED, reason), 500));
    }

    /**
     * 模型判定 {@code isResume=false} 时给用户看的原因。
     *
     * <p>文案里必须带上 {@code documentType}：用户拿到的就不该是一句笼统的
     * "没有识别到"，而是"这份看起来是<合同>（documentType=contract）"——
     * 他才知道自己传错了哪份文件，而不是以为系统坏了。
     */
    private String notResumeByModel(AiResumeParseResult parsed) {
        String type = parsed.documentTypeOrDefault();
        StringBuilder sb = new StringBuilder()
                .append("这份文件看起来是")
                .append(documentTypeLabel(type))
                .append("（documentType=").append(type).append("），不是简历。");
        String why = abbreviate(parsed.getRejectReason(), 60);
        if (!why.isBlank()) {
            sb.append("判定理由：").append(why).append("。");
        }
        sb.append("请上传 PDF/Word 格式的简历，或手动填写。");
        return sb.toString();
    }

    /** documentType → 中文说法。认不出来的类型说"其它文档"，不把英文原样甩给用户。 */
    private String documentTypeLabel(String documentType) {
        return switch (documentType) {
            case "resume" -> "简历";
            case "contract" -> "合同";
            case "invoice" -> "发票或报价单";
            case "paper" -> "论文";
            default -> "其它文档";
        };
    }

    // ==================== T105：非简历判定 ====================

    /**
     * 正文是否"等于没读到"。
     *
     * <p>按**去空白后的字数**算，而不是 {@code String#isBlank}：OCR 对着一张大图
     * 经常吐出几十个空格和换行，{@code isBlank} 会认为"有内容"，字数才是真信号。
     */
    private boolean isBlankText(String text) {
        return compactLength(text) < MIN_TEXT_CHARS;
    }

    /** 去掉所有空白字符后的长度。 */
    private int compactLength(String text) {
        return text == null ? 0 : text.replaceAll("\\s+", "").length();
    }

    /**
     * 解析结果里有没有"任何一个简历要素"。
     *
     * <p><b>T167 之后它的定位变了</b>：原来是"唯一的判定器"，于是合同里出现一个手机号
     * 就整条过 —— 这正是用户实测到的问题。现在它退到<b>最后一道兜底</b>：
     * 前面已经过了"本地结构门"和"模型 isResume"两层，到这里还全空，
     * 基本只剩"图里没字 / 模型啥也没答出来"两种情况。
     *
     * <p>判据仍然刻意宽（命中一类就算），因为到这一步再从严只会误杀残缺简历。
     */
    private boolean hasAnyResumeContent(AiResumeParseResult parsed) {
        if (parsed == null) {
            return false;
        }
        if (!isAllBlank(parsed.getFullName(), parsed.getEmail(), parsed.getPhone(), parsed.getSummary())) {
            return true;
        }
        return !isEmpty(parsed.getEducations())
                || !isEmpty(parsed.getWorkExperiences())
                || !isEmpty(parsed.getSkills());
    }

    private boolean isEmpty(List<?> list) {
        return list == null || list.isEmpty();
    }

    private int size(List<?> list) {
        return list == null ? 0 : list.size();
    }
}
