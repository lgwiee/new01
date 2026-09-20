package com.smartrecruit.match.service.rule;

import com.smartrecruit.match.dto.MatchExplainResponse;
import com.smartrecruit.match.feign.dto.JobDetailDTO;
import com.smartrecruit.match.scoring.MatchScoreConstants;
import com.smartrecruit.match.scoring.model.MatchScoreResult;
import com.smartrecruit.match.scoring.model.RequirementScore;
import com.smartrecruit.match.scoring.model.ResumeProfile;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * AI 解读的「规则内核」（T46 / E1-E2）。
 *
 * <h3>为什么要有这一类</h3>
 * E1 的原始设计要求写着：<b>规则驱动的部分必须能独立工作，AI 只是加成 —— 这样没 Key 也能演示</b>。
 * 但落地时 {@code matchReason / interviewTips / resumeAdvice} 三个字段只从 AI 的 JSON 里赋值，
 * 没有规则分支，于是没 Key 的账号打完接口拿到的是三个空字段，前端整块隐藏 —— 这条要求等于没落地。
 * 本类就是把这条要求补齐：AI 不出文案时，用<b>已经算出来的规则结果</b>把三段填上。
 *
 * <h3>⛔ 最重要的一条：不许编造</h3>
 * 本类<b>不产生任何新的事实</b>。每一条文案例都必须挂在下面某一类实参上：
 * <ul>
 *   <li>{@code gaps} 里真实的缺失技能名；</li>
 *   <li>{@code gapNotes} 里真实的缺口说明；</li>
 *   <li>{@code requirements} 里判定为 {@code strong} 的真实成立项；</li>
 *   <li>{@code highlights} 里真实成立的亮点；</li>
 *   <li>岗位 / 简历里已有的字段值（学历、经验要求、技能名、城市、薪资）。</li>
 * </ul>
 * 因此<b>不会出现</b>"你有 5 年经验""该项目使用 Kafka""建议考取 XX 证书"这类简历里没有的东西 ——
 * 模板里每一个 {@code {}} 都是上面这些实参之一，没有实参可填的模板不会被输出。
 * 每条产出的 {@link RuleAdvice.AdviceItem#sourceRef()} 记着它出自哪一条，可被离线脚本逐条核对。
 *
 * <h3>为什么放在 service/rule 而不是 service/ai</h3>
 * 这里一行 AI 调用都没有：不依赖模型、不联网、不消耗额度、不会超时。
 * 放在 {@code service/ai/} 下会让人误以为"这也是 AI 的一路"，与"标注来源"的意图相悖。
 *
 * <h3>它不是什么</h3>
 * 不改 {@code MatchScoringEngine} 的算分逻辑，一个字都没碰评分；
 * 也不改 {@code aiAvailable} 的语义 —— 那个字段继续表示"本次 AI 是否真的可用"。
 */
@Slf4j
@Component
public class RuleAdviceGenerator {

    /** {@code adviceSource} 取值为"规则生成"时的常量。 */
    public static final String SOURCE_RULE = "rule";

    /** {@code adviceSource} 取值为"模型生成"时的常量。 */
    public static final String SOURCE_AI = "ai";

    /** 面试建议最多给几条：太少说不透，太多就变成灌水，也与 AI 那一路的"3 条"对齐。 */
    private static final int MAX_INTERVIEW_TIPS = 3;

    /** 简历建议最多给几条。 */
    private static final int MAX_RESUME_ADVICE = 3;

    /** 匹配理由里最多复述几条亮点。 */
    private static final int MAX_REASON_HIGHLIGHTS = 3;

    /** gapNote 的三种前缀，解析要求名时要先剥掉。 */
    private static final String[] GAP_NOTE_PREFIXES = {"（推断项，不降档）", "【硬性缺口】", "缺口："};

    /** 这类 gapNote 说的是"岗位没给技能标签"，不是候选人的问题，不生成改进建议。 */
    private static final String NO_SKILL_TAG_NOTE = "岗位没有提供技能标签";

    /**
     * 按规则结果生成三段文案。
     *
     * @param scored  规则引擎已算出的匹配结果（本方法不改动它）
     * @param profile 简历侧真实字段（学历、工作月数、期望城市/薪资、技能名）
     * @param job     岗位侧真实字段（学历/经验要求等）
     */
    public RuleAdvice generate(MatchScoreResult scored, ResumeProfile profile, JobDetailDTO job) {
        RuleAdvice out = new RuleAdvice();
        out.setMatchReason(buildMatchReason(scored));
        out.setMatchReasonSource("MatchScoreResult(total/band/bandLabel/gateApplied/highlights/gaps/gapNotes)");
        out.setInterviewTips(buildInterviewTips(scored, job));
        out.setResumeAdvice(buildResumeAdvice(scored, profile, job));
        return out;
    }

    /**
     * 把规则文案填进响应，并把 {@code adviceSource} 置为 {@code "rule"}。
     *
     * <p>整个方法吞掉自己的异常：规则文案是锦上添花，它自己炸了也不该让接口 500
     * （"永不失败"契约）。真出问题时降级成"没有文案"，与改动前的行为一致。
     */
    public void fillInto(MatchScoreResult scored, ResumeProfile profile, JobDetailDTO job,
                         MatchExplainResponse target) {
        try {
            RuleAdvice advice = generate(scored, profile, job);
            boolean any = false;
            if (hasText(advice.getMatchReason())) {
                target.setMatchReason(advice.getMatchReason());
                any = true;
            }
            if (!advice.getInterviewTips().isEmpty()) {
                target.setInterviewTips(texts(advice.getInterviewTips()));
                any = true;
            }
            if (!advice.getResumeAdvice().isEmpty()) {
                target.setResumeAdvice(texts(advice.getResumeAdvice()));
                any = true;
            }
            // 一条都没生成出来就别标 rule —— 标了前端会以为"有内容但没取到"。
            if (any) {
                target.setAdviceSource(SOURCE_RULE);
            }
        } catch (Exception e) {
            log.warn("规则文案生成失败，本次降级为无文案（不影响规则匹配结果）", e);
        }
    }

    // ==================== 匹配理由：只复述已算出的事实 ====================

    /**
     * 匹配理由。
     *
     * <p>刻意<b>只做复述</b>：分数、档位、闸门、亮点条数、缺口条数，全部来自 {@code scored}。
     * 不引入任何"你很适合""前景很好"这类无法溯源的评价。
     */
    private static String buildMatchReason(MatchScoreResult scored) {
        if (scored == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("规则匹配得分 ").append(fmtScore(scored.getTotal()))
          .append(" 分，档位 ").append(orDash(scored.getBand()))
          .append("（").append(orDash(scored.getBandLabel())).append("）");
        if (scored.isGateApplied() && hasText(scored.getGateReason())) {
            sb.append("；已按单向闸门封顶：").append(scored.getGateReason());
        }
        sb.append("。");

        List<String> highlights = nonBlank(scored.getHighlights());
        List<String> gaps = nonBlank(scored.getGaps());
        List<String> gapNotes = nonBlank(scored.getGapNotes());

        if (!highlights.isEmpty()) {
            List<String> shown = highlights.subList(0, Math.min(MAX_REASON_HIGHLIGHTS, highlights.size()));
            sb.append("已成立的优势：").append(String.join("；", shown)).append("。");
        }
        if (!gaps.isEmpty()) {
            sb.append("待补充技能 ").append(gaps.size()).append(" 项：")
              .append(String.join("、", gaps)).append("。");
        }
        if (!gapNotes.isEmpty()) {
            sb.append("另有 ").append(gapNotes.size()).append(" 项缺口说明，见左侧「待补充项」。");
        }
        if (highlights.isEmpty() && gaps.isEmpty() && gapNotes.isEmpty()) {
            sb.append("本次规则引擎未产出亮点或缺口条目，结论仅基于五维得分。");
        }
        return sb.toString();
    }

    // ==================== 面试准备建议 ====================

    /**
     * 面试建议分两种来源，都只讲真实成立的事：
     * <ol>
     *   <li>判定为 {@code strong} 的岗位要求 —— "这条你已具备，面试可重点展开"；</li>
     *   <li>真实存在的缺口 —— "这条你没满足，面试官可能追问，先想好怎么说"。</li>
     * </ol>
     * 前者优先；前者不够 2 条时用 {@code highlights} 补齐；最后才补缺口项。
     */
    private static List<RuleAdvice.AdviceItem> buildInterviewTips(MatchScoreResult scored, JobDetailDTO job) {
        List<RuleAdvice.AdviceItem> tips = new ArrayList<>();
        if (scored == null) {
            return tips;
        }

        // ① 已具备的要求（requirements 中 match=strong），按重要性从高到低
        List<RequirementScore> strong = new ArrayList<>();
        for (RequirementScore req : nullSafe(scored.getRequirements())) {
            if (req != null && MatchScoreConstants.MATCH_STRONG.equals(req.getMatch()) && hasText(req.getName())) {
                strong.add(req);
            }
        }
        strong.sort(Comparator.comparingInt(r -> -importanceRank(r.getImportance())));
        for (RequirementScore req : strong) {
            if (tips.size() >= MAX_INTERVIEW_TIPS) {
                break;
            }
            ReqName n = parseReqName(req.getName());
            String text;
            if (n.hasValue()) {
                text = "岗位对" + n.label() + "的要求是 " + n.value()
                        + "，规则判定你已满足 —— 面试可如实陈述并准备佐证材料";
            } else {
                text = "岗位明确列出「" + n.label() + "」，规则判定你已具备 —— 面试可重点展开这一项的实际用法";
            }
            tips.add(new RuleAdvice.AdviceItem(text, "requirements",
                    req.getName() + "（match=strong，importance=" + req.getImportance() + "）"));
        }

        // ② 用亮点补齐（highlight 本身就是一句真实成立的结论，直接引用）
        for (String highlight : nonBlank(scored.getHighlights())) {
            if (tips.size() >= 2 || tips.size() >= MAX_INTERVIEW_TIPS) {
                break;
            }
            tips.add(new RuleAdvice.AdviceItem(
                    "这一项是你的优势，面试可重点展开 —— " + highlight,
                    "highlights", highlight));
        }

        // ③ 真实缺口：提前准备怎么说。推断项不参与扣分，也就不拿来当追问点。
        for (String note : nonBlank(scored.getGapNotes())) {
            if (tips.size() >= MAX_INTERVIEW_TIPS) {
                break;
            }
            if (note.startsWith("（推断项，不降档）") || note.startsWith(NO_SKILL_TAG_NOTE)) {
                continue;
            }
            ReqName n = parseReqName(note);
            if (!hasText(n.label())) {
                continue;
            }
            String what = n.hasValue() ? n.label() + "（" + n.value() + "）" : n.label();
            tips.add(new RuleAdvice.AdviceItem(
                    "面试官可能会追问 " + what + " —— 规则判定你目前未满足，建议提前准备一段如实说明",
                    "gapNotes", note));
        }

        if (tips.isEmpty()) {
            tips.add(new RuleAdvice.AdviceItem(
                    "本次规则引擎未产出可引用的优势或缺口条目，暂无针对性的面试建议",
                    "score", "highlights/gapNotes/requirements(strong) 均为空"));
        }
        return tips;
    }

    // ==================== 简历改进建议 ====================

    /**
     * 简历建议只从<b>真实缺口</b>来：缺失技能名（{@code gaps}）→ 建议补什么；
     * 缺口说明（{@code gapNotes}）→ 学历/经验怎么补。
     *
     * <p>没有任何缺口时<b>不硬凑</b>：宁可只给一条"本次未发现缺口"，也不编一条看起来专业的建议。
     */
    private static List<RuleAdvice.AdviceItem> buildResumeAdvice(MatchScoreResult scored,
                                                                 ResumeProfile profile,
                                                                 JobDetailDTO job) {
        List<RuleAdvice.AdviceItem> advice = new ArrayList<>();
        if (scored == null) {
            return advice;
        }

        // ① 缺失技能：只填真实技能名
        for (String skill : nonBlank(scored.getGaps())) {
            if (advice.size() >= MAX_RESUME_ADVICE) {
                break;
            }
            advice.add(new RuleAdvice.AdviceItem(
                    "岗位要求 " + skill + "，简历中未命中 —— 建议在简历中补充相关项目经历或学习证明",
                    "gaps", skill));
        }

        // ② 缺口说明：学历 / 经验按各自字段给具体值，其余走通用模板
        for (String note : nonBlank(scored.getGapNotes())) {
            if (advice.size() >= MAX_RESUME_ADVICE) {
                break;
            }
            if (note.startsWith(NO_SKILL_TAG_NOTE)) {
                continue;
            }
            boolean inferred = note.startsWith("（推断项，不降档）");
            ReqName n = parseReqName(note);
            if (!hasText(n.label())) {
                continue;
            }
            advice.add(new RuleAdvice.AdviceItem(resumeAdviceText(n, inferred, profile, job), "gapNotes", note));
        }

        if (advice.isEmpty()) {
            advice.add(new RuleAdvice.AdviceItem(
                    "本次规则引擎未在简历与岗位之间发现技能或要求缺口，暂无基于规则的简历改进建议",
                    "score", "gaps 与 gapNotes 均为空"));
        }
        return advice;
    }

    private static String resumeAdviceText(ReqName n, boolean inferred, ResumeProfile profile, JobDetailDTO job) {
        String label = n.label();
        if (label.contains("学历")) {
            String required = hasText(job == null ? null : job.getEducationRequired())
                    ? job.getEducationRequired() : (n.hasValue() ? n.value() : "—");
            String mine = profile != null && hasText(profile.getDegree()) ? profile.getDegree() : "简历中未填写";
            return "岗位对学历的要求是 " + required + "，你当前为 " + mine
                    + " —— 建议在简历中补充说明，并准备可出示的佐证材料";
        }
        if (label.contains("经验")) {
            String required = hasText(job == null ? null : job.getExperienceRequired())
                    ? job.getExperienceRequired() : (n.hasValue() ? n.value() : "—");
            String mine = profile != null ? profile.getWorkMonths() + " 个月" : "简历中未填写";
            return "岗位对经验的要求是 " + required + "，你当前为 " + mine
                    + " —— 建议在简历中列明可对应的项目或实习时长";
        }
        if (inferred) {
            return "岗位有一条推断类要求「" + label + "」，简历文本中未见对应内容 —— 如确有相关经历，"
                    + "建议在简历中写明（该项为推断，不参与扣分）";
        }
        String what = n.hasValue() ? label + "（" + n.value() + "）" : label;
        return "岗位要求 " + what + "，简历中未命中 —— 建议在简历中补充相关项目经历或学习证明";
    }

    // ==================== 小工具 ====================

    /**
     * 把"学历要求：本科""Java"这类要求名拆成 标签 + 取值。
     *
     * <p>拆出来是为了把<b>真实取值</b>填进模板（"岗位对学历的要求是 本科"），
     * 而不是把整条 gapNote 原样塞给用户。取值取不到时 {@link #hasValue()} 为 false，
     * 调用方会退回不带取值的模板 —— 绝不用猜的值填空。
     */
    private static ReqName parseReqName(String raw) {
        if (!hasText(raw)) {
            return new ReqName("", "", false);
        }
        String s = raw.trim();
        for (String prefix : GAP_NOTE_PREFIXES) {
            if (s.startsWith(prefix)) {
                s = s.substring(prefix.length()).trim();
                break;
            }
        }
        // 截到第一个元数据分隔符为止，"学历要求：本科" 里的冒号不是元数据，不能在这步切。
        int cut = s.length();
        for (char c : new char[]{'（', '，', '。'}) {
            int i = s.indexOf(c);
            if (i >= 0 && i < cut) {
                cut = i;
            }
        }
        String head = s.substring(0, cut).trim();

        int colon = head.indexOf('：');
        if (colon > 0) {
            String left = head.substring(0, colon).trim();
            String right = head.substring(colon + 1).trim();
            if (left.endsWith("要求") && left.length() > 2) {
                return new ReqName(left.substring(0, left.length() - 2), right, true);
            }
            return new ReqName(left, "", false);
        }
        return new ReqName(head, "", false);
    }

    private record ReqName(String label, String value, boolean hasValue) {}

    private static int importanceRank(String importance) {
        if (importance == null) {
            return 0;
        }
        return switch (importance) {
            case MatchScoreConstants.IMPORTANCE_CRITICAL -> 5;
            case MatchScoreConstants.IMPORTANCE_HIGH -> 4;
            case MatchScoreConstants.IMPORTANCE_MEANINGFUL -> 3;
            case MatchScoreConstants.IMPORTANCE_PREFERRED -> 2;
            case MatchScoreConstants.IMPORTANCE_LOW_SIGNAL -> 1;
            default -> 0;
        };
    }

    private static String fmtScore(BigDecimal total) {
        return total == null ? "—" : total.stripTrailingZeros().toPlainString();
    }

    private static List<String> texts(List<RuleAdvice.AdviceItem> items) {
        List<String> out = new ArrayList<>(items.size());
        for (RuleAdvice.AdviceItem item : items) {
            out.add(item.text());
        }
        return out;
    }

    private static List<String> nonBlank(List<String> list) {
        List<String> out = new ArrayList<>();
        if (list == null) {
            return out;
        }
        for (String s : list) {
            if (hasText(s)) {
                out.add(s.trim());
            }
        }
        return out;
    }

    private static <T> List<T> nullSafe(List<T> list) {
        return list == null ? new ArrayList<>() : list;
    }

    private static String orDash(String s) {
        return hasText(s) ? s : "—";
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
