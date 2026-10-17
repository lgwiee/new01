package com.smartrecruit.match.recall;

import com.smartrecruit.match.scoring.model.JobProfile;
import com.smartrecruit.match.scoring.model.JobSkillRef;
import com.smartrecruit.match.scoring.model.ResumeProfile;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * T87 召回层：纯布尔候选预筛。
 *
 * <p><b>铁律（判据 C1）：本类严禁 import / 调用 {@code MatchScoringEngine}。</b>
 * 一旦在召回阶段引入五维加权分，就退化成"把阈值提前挪一挪"的单段（用户点名的坑②），
 * 所以这层只有 and / or / not 的布尔信号：岗位是否<b>有技能交叠</b>、是否<b>城市匹配</b>。
 *
 * <p><b>高召回、低精度</b>：只有"技能零交叠 <b>且</b> 城市不匹配"二者同时成立才丢弃，
 * 即"这个岗位对简历既无技能信号也无地点信号"才不进重排。
 * 这样能确保盲标 ground truth 里被判定"应推"的岗位不会在召回阶段被漏掉（判据 C2）。
 * 经验 / 学历不纳入召回丢弃——它们是重排阶段五维打分要精细权衡的信号，不是粗筛该用的硬门槛。
 *
 * <p>设计为"保守预筛"而非"激进压缩"：在 333 岗位量级下，召回层的价值是架构叙事 +
 * 一个可量化的 recall@k 数字，而不是性能（性能上全量打分毫无压力）。所以宁松勿紧。
 */
@Slf4j
@Component
public class RecallCandidateSelector {

    /**
     * 判定岗位是否进入重排候选集。
     *
     * @return true = 保留（进入重排）；false = 丢弃（召回阶段滤掉）
     */
    public boolean isCandidate(ResumeProfile resume, JobProfile job) {
        if (resume == null || job == null) {
            return true; // 缺数据时保守保留，绝不因此漏推
        }
        boolean skillOverlap = hasSkillOverlap(resume, job);
        boolean cityMatch = cityMatches(resume.getExpectedCity(), job.getCity());

        // 判据 C2 守卫：技能、城市两条信号都没有才丢弃。
        boolean drop = !skillOverlap && !cityMatch;
        return !drop;
    }

    private boolean hasSkillOverlap(ResumeProfile resume, JobProfile job) {
        Set<Long> resumeSkills = resume.getSkillIds();
        if (resumeSkills == null || resumeSkills.isEmpty()) {
            return false;
        }
        if (job.getSkills() == null || job.getSkills().isEmpty()) {
            return false;
        }
        for (JobSkillRef ref : job.getSkills()) {
            if (ref.getSkillId() != null && resumeSkills.contains(ref.getSkillId())) {
                return true;
            }
        }
        return false;
    }

    private boolean cityMatches(String expected, String jobCity) {
        if (expected == null || jobCity == null) {
            return false; // 任一方缺城市数据时不靠城市信号，交给技能信号判定
        }
        // 广州 ⇄ 广州天河区 这类"市↔市辖区"包含关系都算命中；双向 contains 覆盖顺序不定。
        return jobCity.startsWith(expected)
                || expected.startsWith(jobCity)
                || jobCity.contains(expected);
    }
}
