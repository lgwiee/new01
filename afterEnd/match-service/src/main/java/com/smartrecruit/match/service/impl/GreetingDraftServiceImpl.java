package com.smartrecruit.match.service.impl;

import com.smartrecruit.common.exception.BusinessException;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import com.smartrecruit.match.dto.GreetingDraftResponse;
import com.smartrecruit.match.feign.JobFeignClient;
import com.smartrecruit.match.feign.UserAiFeignClient;
import com.smartrecruit.match.feign.dto.AiChatRequestDTO;
import com.smartrecruit.match.feign.dto.AiChatResponseDTO;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.mapper.ScoringDataMapper;
import com.smartrecruit.match.scoring.ScoringDataLoader;
import com.smartrecruit.match.scoring.model.JobSkillRow;
import com.smartrecruit.match.scoring.model.ResumeProfile;
import com.smartrecruit.match.scoring.model.WorkFactRow;
import com.smartrecruit.match.service.GreetingDraftService;
import com.smartrecruit.match.service.ai.GreetingDraftAssistant;
import com.smartrecruit.match.support.GreetingGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 招呼语草稿实现（T211）。
 *
 * <p>整条链路在这里收口，顺序刻意是"能用模板先兜住，再去调模型"：
 * <pre>
 * ① 技能完全不重合 → 直接中性模板（不调模型：省额度，且结果可复现）
 * ② 有重合 → 调模型 → 输出清洗 → 长度/正则校验
 * ③ 校验不过 → 重试一次（提示不要出现联系方式/薪资）
 * ④ 仍不过 / 模型失败 / 超时 → 中性模板，fallback=true，HTTP 200
 * </pre>
 *
 * <p><b>红线（写在这里是为了让后来改代码的人看得见）</b>：
 * 本类不 import 任何 HTTP 客户端、不读 Cookie、不碰任何招聘平台；
 * 请求体里连"发给谁"的字段都没有。草稿存不存在、发不发，完全在用户手里。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GreetingDraftServiceImpl implements GreetingDraftService {

    /** 最多尝试 2 次（首次 + 被拦截后重试一次），与工单口径一致。 */
    private static final int MAX_ATTEMPTS = 2;

    /** 提示词里最多列几个技能：越多越容易写成流水账，也越容易越界谈薪资。 */
    private static final int MAX_SKILLS_IN_PROMPT = 5;

    private static final String CHANNEL_NONE = "none";

    private final ScoringDataLoader scoringDataLoader;

    private final ScoringDataMapper scoringDataMapper;

    private final JobFeignClient jobFeignClient;

    private final UserAiFeignClient userAiFeignClient;

    private final GreetingDraftAssistant greetingDraftAssistant;

    @Override
    public GreetingDraftResponse draft(String authorization, ResumeDTO resume, Long jobId) {
        if (resume == null) {
            // 契约防御：调用方必须先过 MatchController#resumeDenial。
            throw new IllegalArgumentException("简历不能为空");
        }
        JobDetailDTO job = getJob(jobId);
        if (job == null) {
            throw new BusinessException(ResultCode.JOB_NOT_FOUND);
        }

        // 与匹配分共用同一套画像装配（技能 / 工作月数），不另写一份口径。
        ResumeProfile profile = scoringDataLoader.loadResumeProfile(resume);
        List<JobSkillRow> jobSkills = loadJobSkills(jobId);

        Set<Long> resumeSkillIds = new LinkedHashSet<>(profile.getSkillIds());
        List<String> hitSkillNames = new ArrayList<>();
        for (JobSkillRow row : jobSkills) {
            if (row != null && row.getSkillId() != null && resumeSkillIds.contains(row.getSkillId())) {
                hitSkillNames.add(row.getSkillName());
            }
        }

        GreetingDraftAssistant.Facts facts = buildFacts(profile, job, jobSkills);

        // ---- ① 技能完全不重合：直接中性模板 ----
        // 为什么连模型都不调：模型在"零重合"时最容易把岗位要求复述成"我会"，
        // 而这段文案是要发给招聘方的。宁可给一段平淡但真实的模板，也不赌模型这次很乖。
        if (hitSkillNames.isEmpty()) {
            if (profile.getSkillNames().isEmpty()) {
                log.info("招呼语草稿：简历无技能，走模板兜底。resumeId={}, jobId={}", resume.getId(), jobId);
                return templateResponse(facts, false, "简历里还没有技能标签，已使用中性模板；建议先补充技能部分再沟通。");
            }
            log.info("招呼语草稿：技能与岗位零重合，走中性模板。resumeId={}, jobId={}", resume.getId(), jobId);
            return templateResponse(facts, true,
                    "该岗位要求的技能与你的简历没有重合，已使用中性模板；建议先补充与该岗位相关的经历再沟通。");
        }

        // ---- ② 调模型（失败/超时都不许 500） ----
        String text = null;
        String lastBlockedRule = null;
        boolean lengthRejected = false;
        String basePrompt = greetingDraftAssistant.userPrompt(facts);
        AiChatRequestDTO chatRequest = new AiChatRequestDTO();
        chatRequest.setSystemPrompt(greetingDraftAssistant.systemPrompt());
        chatRequest.setUserPrompt(basePrompt);
        chatRequest.setMaxTokens(GreetingDraftAssistant.MAX_TOKENS);

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            String content = callModel(authorization, chatRequest);
            if (content == null) {
                break;
            }
            String candidate = greetingDraftAssistant.parse(content);
            if (candidate == null) {
                log.warn("招呼语草稿：模型返回空正文（第 {} 次），resumeId={}, jobId={}", attempt, resume.getId(), jobId);
                continue;
            }
            String blockedRule = GreetingGuard.detect(candidate);
            if (blockedRule != null) {
                lastBlockedRule = blockedRule;
                log.warn("招呼语草稿：第 {} 次输出命中拦截规则 {}，已丢弃。resumeId={}, jobId={}",
                        attempt, blockedRule, resume.getId(), jobId);
                // 重试时把"为什么被拦"告诉模型，避免它第二次又犯同一个错。
                chatRequest.setUserPrompt(basePrompt
                        + "\n\n注意：上一版因为出现「" + describeRule(blockedRule)
                        + "」被系统拦截了。请重新输出，绝对不要出现任何联系方式、薪资、微信/QQ、承诺性表述。");
                continue;
            }
            int length = GreetingDraftAssistant.codePointLength(candidate);
            if (!GreetingDraftAssistant.lengthAcceptable(candidate)) {
                lengthRejected = true;
                log.warn("招呼语草稿：第 {} 次输出长度 {} 不在 {}~{} 字，已丢弃。resumeId={}, jobId={}",
                        attempt, length, GreetingDraftAssistant.HARD_MIN, GreetingDraftAssistant.HARD_MAX,
                        resume.getId(), jobId);
                // 超长/过短同样要告诉模型具体字数：只复述规则它还会写 140 字。
                chatRequest.setUserPrompt(basePrompt
                        + "\n\n注意：上一版写了 " + length + " 字，超出要求的 60~120 字。"
                        + "请压缩到 100 字左右重新输出，只保留身份、1~2 个匹配技能、一句收尾，不要罗列全部技能。");
                continue;
            }
            text = candidate;
            break;
        }

        // ---- ④ 没拿到可用文案：模板兜底（HTTP 200，不报错） ----
        if (text == null) {
            String note;
            if (lastBlockedRule != null) {
                note = "AI 生成的草稿含有不该出现的内容（" + describeRule(lastBlockedRule)
                        + "），已使用中性模板；可以自己改一改再发。";
            } else if (lengthRejected) {
                note = "AI 生成的草稿长度不合规（要求 60~120 字），已使用中性模板；可以自己改一改再发。";
            } else {
                note = "AI 暂时不可用，已使用中性模板；可以自己改一改再发。";
            }
            log.info("招呼语草稿：走模板兜底（blockedRule={}, lengthRejected={}）。resumeId={}, jobId={}",
                    lastBlockedRule, lengthRejected, resume.getId(), jobId);
            return templateResponse(facts, true, note);
        }

        GreetingDraftResponse response = new GreetingDraftResponse();
        response.setText(text);
        response.setFallback(false);
        response.setUsedFacts(collectUsedFacts(text, profile, job));
        log.info("招呼语草稿：模型生成成功，长度={}，resumeId={}, jobId={}",
                GreetingDraftAssistant.codePointLength(text), resume.getId(), jobId);
        return response;
    }

    /**
     * 调一次模型，返回原始正文；任何失败都返回 {@code null}（绝不抛到 Controller）。
     */
    private String callModel(String authorization, AiChatRequestDTO chatRequest) {
        try {
            Result<AiChatResponseDTO> feignResult = userAiFeignClient.chat(authorization, chatRequest);
            AiChatResponseDTO data = feignResult == null ? null : feignResult.getData();
            if (data == null || !data.isOk()) {
                log.warn("招呼语草稿：AI 未返回可用内容，source={}，reason={}",
                        data == null ? CHANNEL_NONE : data.getSource(),
                        data == null ? "响应为空" : data.getReason());
                return null;
            }
            return data.getContent();
        } catch (Exception e) {
            // 跨服务失败（超时 / 503 / Nacos 抖动）只降级，不 500。
            log.warn("招呼语草稿：调用 user-service 的 AI 转发失败，本次走模板兜底", e);
            return null;
        }
    }

    private GreetingDraftAssistant.Facts buildFacts(ResumeProfile profile, JobDetailDTO job,
                                                    List<JobSkillRow> jobSkills) {
        List<String> resumeSkillNames = new ArrayList<>(profile.getSkillNames());
        List<String> jobSkillNames = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JobSkillRow row : jobSkills) {
            if (row != null && row.getSkillName() != null && seen.add(row.getSkillName())) {
                jobSkillNames.add(row.getSkillName());
            }
        }
        return new GreetingDraftAssistant.Facts(
                joinTop(resumeSkillNames, MAX_SKILLS_IN_PROMPT),
                profile.getWorkMonths(),
                recentWorkText(profile),
                job.getTitle(),
                job.getCompanyName(),
                job.getCity(),
                joinTop(jobSkillNames, MAX_SKILLS_IN_PROMPT));
    }

    /** 最近一段经历的一句话描述（公司 · 职位 · 时间段），没有就返回 null。 */
    private String recentWorkText(ResumeProfile profile) {
        Long resumeId = profile.getResumeId();
        if (resumeId == null) {
            return null;
        }
        try {
            List<WorkFactRow> rows = scoringDataMapper.selectLatestWorkFact(resumeId);
            if (rows == null || rows.isEmpty()) {
                return null;
            }
            WorkFactRow row = rows.get(0);
            List<String> parts = new ArrayList<>();
            if (notBlank(row.getCompanyName())) {
                parts.add(row.getCompanyName().trim());
            }
            if (notBlank(row.getPosition())) {
                parts.add(row.getPosition().trim());
            }
            if (notBlank(row.getDuration())) {
                parts.add(row.getDuration().trim());
            }
            return parts.isEmpty() ? null : String.join(" · ", parts);
        } catch (Exception e) {
            log.warn("读取最近一段工作经历失败，草稿将不带这段事实：resumeId={}", resumeId, e);
            return null;
        }
    }

    /**
     * 中性模板兜底。
     *
     * <p>模板只填<b>已经确定存在的事实</b>：岗位名必有，技能/公司可能为空时换个说法，
     * 不会出现"我有 null 方面经验"这种出现在招聘方的破句。
     */
    private GreetingDraftResponse templateResponse(GreetingDraftAssistant.Facts facts,
                                                   boolean noOverlap, String note) {
        String title = notBlank(facts.getJobTitle()) ? facts.getJobTitle().trim() : "这个岗位";
        String skillText = shortSkillText(facts.getSkills(), 2);
        String jobSkillText = shortSkillText(facts.getJobSkills(), 1);

        String text;
        if (!notBlank(skillText)) {
            text = "你好，我看到" + title + "岗位在招，希望能进一步沟通，了解岗位的具体要求。"
                    + "我的简历还在完善中，会尽快补充与岗位相关的经历。";
        } else if (noOverlap) {
            text = "你好，我对" + title + "这个岗位有兴趣。我的经历主要集中在" + skillText
                    + "方向，和岗位要求的技术栈还不完全重合，但仍希望有机会进一步沟通，了解岗位的具体情况。";
        } else {
            String matchPart = notBlank(jobSkillText)
                    ? "看到岗位要求里有" + jobSkillText + "，和我的经历比较契合"
                    : "和我的经历比较契合";
            text = "你好，我有" + skillText + "方面的经验，" + matchPart
                    + "，希望能进一步沟通，了解一下岗位的具体情况。";
        }

        GreetingDraftResponse response = new GreetingDraftResponse();
        response.setText(text);
        response.setFallback(true);
        response.setNote(note);
        response.setUsedFacts(collectUsedFacts(text, null, null));
        return response;
    }

    /**
     * 只标注**字面出现在正文里**的简历事实。
     *
     * <p>为什么不直接回传"我们喂给模型的全部事实"：模型会忽略一部分输入，
     * 前端照着标注就成了"替模型认领没写的东西"。宁可少标，也不多标。
     * {@code profile}/{@code job} 为 null 时（模板分支）只做技能名的字面匹配。
     */
    private List<String> collectUsedFacts(String text, ResumeProfile profile, JobDetailDTO job) {
        List<String> facts = new ArrayList<>();
        if (text == null) {
            return facts;
        }
        if (profile != null) {
            for (String skill : profile.getSkillNames()) {
                if (notBlank(skill) && text.contains(skill.trim())) {
                    facts.add("技能：" + skill.trim());
                }
            }
        } else {
            // 模板分支：正文里的技能名来自 facts.skills，用简单切分再核对一次字面命中。
            for (String skill : splitSkills(text)) {
                if (text.contains(skill)) {
                    facts.add("技能：" + skill);
                }
            }
        }
        return facts;
    }

    /**
     * 从正文里挑出"看起来像技能名"的片段，用于模板分支的 usedFacts 标注。
     *
     * <p>模板的句式是固定的（"我有 X 方面的经验" / "主要集中在 X 方向"），
     * 所以只在两个已知分隔点之间取值，不做通用 NER —— 那不是这一单要做的事。
     */
    private static List<String> splitSkills(String text) {
        List<String> skills = new ArrayList<>();
        String[] anchors = {"我有", "主要集中在"};
        for (String anchor : anchors) {
            int start = text.indexOf(anchor);
            if (start < 0) {
                continue;
            }
            start += anchor.length();
            int end = text.indexOf("方面", start);
            if (end < 0) {
                end = text.indexOf("方向", start);
            }
            if (end <= start) {
                continue;
            }
            for (String part : text.substring(start, end).split("[、,，/]")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty() && trimmed.length() <= 20) {
                    skills.add(trimmed);
                }
            }
        }
        return skills;
    }

    private List<JobSkillRow> loadJobSkills(Long jobId) {
        try {
            List<JobSkillRow> rows = scoringDataMapper.selectJobSkills(jobId);
            return rows == null ? Collections.emptyList() : rows;
        } catch (Exception e) {
            log.warn("读取 job_skill 失败，本次草稿按「岗位无技能信息」处理：jobId={}", jobId, e);
            return Collections.emptyList();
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

    private static String joinTop(List<String> values, int limit) {
        List<String> picked = new ArrayList<>();
        for (String value : values) {
            if (notBlank(value) && picked.size() < limit) {
                picked.add(value.trim());
            }
        }
        return String.join("、", picked);
    }

    private static String shortSkillText(String joined, int limit) {
        if (!notBlank(joined)) {
            return "";
        }
        String[] parts = joined.split("、");
        List<String> picked = new ArrayList<>();
        for (String part : parts) {
            if (picked.size() >= limit) {
                break;
            }
            if (notBlank(part)) {
                picked.add(part.trim());
            }
        }
        return String.join("、", picked);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /** 把拦截规则名翻成用户看得懂的说法（会出现在 note 里）。 */
    private static String describeRule(String rule) {
        return switch (rule) {
            case "phone" -> "手机号";
            case "email" -> "邮箱";
            case "salary" -> "薪资";
            case "wechat" -> "微信号";
            case "qq" -> "QQ 号";
            case "promise" -> "承诺性表述（保过/内推等）";
            default -> "连续数字（可能被当成联系方式）";
        };
    }
}
