package com.smartrecruit.match.scoring;

import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.mapper.ScoringDataMapper;
import com.smartrecruit.match.scoring.model.JobProfile;
import com.smartrecruit.match.scoring.model.JobSkillRef;
import com.smartrecruit.match.scoring.model.JobSkillRow;
import com.smartrecruit.match.scoring.model.ResumeProfile;
import com.smartrecruit.match.scoring.model.ResumeSkillRow;
import com.smartrecruit.match.scoring.model.SkillRelationRow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把散落在 Feign DTO 与数据库里的原始数据，装配成 {@link MatchScoringEngine} 需要的
 * {@link ResumeProfile} / {@link JobProfile} / {@link SkillRelationGraph}。
 *
 * <p>之所以把装配单独拆一层：引擎要能被离线自检脚本"喂对象直接调"（验收 4/5/6/7/8 都靠这个），
 * 所以引擎不能自己碰数据库；而装配又确实需要数据库，于是两者分开。
 *
 * <p><b>每次调用都重新读一遍，不做跨请求缓存。</b>这几张表加起来不到 400 行，
 * 一次推荐总共 4 条 SQL；换成缓存会引入"库改了但内存没改"的不一致，
 * 而可复现（验收 1）比这点开销重要得多。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ScoringDataLoader {

    /** 工作经历时间段，如 {@code 2025-09 ~ 2026-01}。 */
    private static final Pattern DURATION =
            Pattern.compile("(\\d{4})\\s*\\D{0,3}\\s*(\\d{1,2})?");

    private final ScoringDataMapper scoringDataMapper;

    /** 载入技能关系图。整表 60 行，一次读完。 */
    public SkillRelationGraph loadRelationGraph() {
        List<SkillRelationRow> rows;
        try {
            rows = scoringDataMapper.selectAllRelations();
        } catch (Exception e) {
            // 关系图拿不到时退化为"只用精确技能名匹配"，而不是让整个推荐 500。
            log.warn("读取 skill_relation 失败，本次打分退化为无关系图的精确匹配", e);
            rows = Collections.emptyList();
        }
        return new SkillRelationGraph(rows);
    }

    /**
     * 载入全部岗位的技能要求，按 jobId 分组。
     *
     * <p>返回 {@code Map<jobId, List<JobSkillRef>>}，顺序即 {@code job_skill.id} 升序 ——
     * 这个顺序会被当作 JD 技能清单的"排位"参与重要性判定，所以 ORDER BY 不能省。
     */
    public Map<Long, List<JobSkillRef>> loadJobSkillsByJob() {
        Map<Long, List<JobSkillRef>> map = new LinkedHashMap<>();
        List<JobSkillRow> rows;
        try {
            rows = scoringDataMapper.selectAllJobSkills();
        } catch (Exception e) {
            log.error("读取 job_skill 失败，本次打分所有岗位的技能维度将无法评估", e);
            return map;
        }
        if (rows == null) {
            return map;
        }
        for (JobSkillRow row : rows) {
            if (row.getJobId() == null || row.getSkillId() == null) {
                continue;
            }
            JobSkillRef ref = new JobSkillRef();
            ref.setSkillId(row.getSkillId());
            ref.setSkillName(row.getSkillName());
            ref.setWeight(row.getWeight());
            map.computeIfAbsent(row.getJobId(), k -> new ArrayList<>()).add(ref);
        }
        return map;
    }

    /** 用岗位 DTO + 已载入的技能映射，组装打分用的 {@link JobProfile}。 */
    public JobProfile buildJobProfile(JobDetailDTO dto, Map<Long, List<JobSkillRef>> jobSkillsByJob) {
        JobProfile p = new JobProfile();
        if (dto == null) {
            return p;
        }
        p.setId(dto.getId());
        p.setTitle(dto.getTitle());
        p.setCompanyName(dto.getCompanyName());
        p.setCity(dto.getCity());
        p.setSalaryRange(dto.getSalaryRange());
        p.setExperienceRequired(dto.getExperienceRequired());
        p.setEducationRequired(dto.getEducationRequired());
        p.setDescription(dto.getDescription());
        List<JobSkillRef> skills = jobSkillsByJob == null ? null : jobSkillsByJob.get(dto.getId());
        if (skills != null) {
            p.setSkills(skills);
        }
        return p;
    }

    /** 组装打分用的 {@link ResumeProfile}：简历主表字段 + 技能 + 学历 + 累计工作年限。 */
    public ResumeProfile loadResumeProfile(ResumeDTO dto) {
        ResumeProfile p = new ResumeProfile();
        if (dto == null) {
            return p;
        }
        p.setResumeId(dto.getId());
        p.setFullName(dto.getFullName());
        p.setExpectedCity(dto.getExpectedCity());
        p.setExpectedSalary(dto.getExpectedSalary());
        p.setSummary(dto.getSummary());

        Long resumeId = dto.getId();
        StringBuilder text = new StringBuilder();
        if (dto.getSummary() != null) {
            text.append(dto.getSummary()).append(' ');
        }

        if (resumeId != null) {
            // ---- 技能 ----
            try {
                List<ResumeSkillRow> skills = scoringDataMapper.selectResumeSkills(resumeId);
                if (skills != null) {
                    for (ResumeSkillRow row : skills) {
                        if (row.getSkillId() == null) {
                            continue;
                        }
                        p.getSkillIds().add(row.getSkillId());
                        if (row.getSkillName() != null) {
                            p.getSkillNames().add(row.getSkillName());
                            p.getSkillNameById().put(row.getSkillId(), row.getSkillName());
                            text.append(row.getSkillName()).append(' ');
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("读取 resume_skill 失败：resumeId={}", resumeId, e);
            }

            // ---- 学历（多条取最高） ----
            try {
                List<String> degrees = scoringDataMapper.selectResumeDegrees(resumeId);
                p.setDegree(highestDegree(degrees));
                appendAll(text, scoringDataMapper.selectResumeEducationDescriptions(resumeId));
            } catch (Exception e) {
                log.warn("读取 resume_education 失败：resumeId={}", resumeId, e);
            }

            // ---- 工作年限 ----
            try {
                List<String> durations = scoringDataMapper.selectResumeWorkDurations(resumeId);
                p.setWorkMonths(sumWorkMonths(durations));
                appendAll(text, scoringDataMapper.selectResumeWorkDescriptions(resumeId));
            } catch (Exception e) {
                log.warn("读取 resume_work_experience 失败：resumeId={}", resumeId, e);
            }
        }

        p.setResumeText(text.toString().toLowerCase());
        return p;
    }

    private static void appendAll(StringBuilder sb, List<String> parts) {
        if (parts == null) {
            return;
        }
        for (String part : parts) {
            if (part != null && !part.isEmpty()) {
                sb.append(part).append(' ');
            }
        }
    }

    /** 多条学历里取序数最高的那个，返回原文。 */
    static String highestDegree(List<String> degrees) {
        if (degrees == null || degrees.isEmpty()) {
            return null;
        }
        String best = null;
        int bestRank = -1;
        for (String d : degrees) {
            int rank = MatchScoringEngine.educationRank(d);
            if (rank > bestRank) {
                bestRank = rank;
                best = d;
            }
        }
        return best;
    }

    /**
     * 把若干"起止时间"文本累加成工作月数。
     *
     * <p>示例：{@code 2025-09 ~ 2026-01} → {@code (2026-2025)*12 + (1-9) = 4} 个月。
     * 只有开始时间（还在职）时，用当前时间补结束时间。
     * 一段时间都解析不出来就计 0 —— 宁可低估年限走"经验不足"，也不要凭空拔高。
     */
    static int sumWorkMonths(List<String> durations) {
        if (durations == null || durations.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (String duration : durations) {
            if (duration == null || duration.trim().isEmpty()) {
                continue;
            }
            List<int[]> points = new ArrayList<>();
            Matcher m = DURATION.matcher(duration);
            while (m.find()) {
                int year = Integer.parseInt(m.group(1));
                int month = m.group(2) == null ? 1 : Integer.parseInt(m.group(2));
                if (month < 1 || month > 12) {
                    month = 1;
                }
                points.add(new int[]{year, month});
            }
            if (points.size() >= 2) {
                for (int i = 0; i + 1 < points.size(); i += 2) {
                    total += monthsBetween(points.get(i), points.get(i + 1));
                }
            } else if (points.size() == 1) {
                java.time.LocalDate now = java.time.LocalDate.now();
                total += monthsBetween(points.get(0), new int[]{now.getYear(), now.getMonthValue()});
            }
        }
        return Math.max(0, total);
    }

    private static int monthsBetween(int[] start, int[] end) {
        int months = (end[0] - start[0]) * 12 + (end[1] - start[1]);
        return Math.max(0, months);
    }
}
