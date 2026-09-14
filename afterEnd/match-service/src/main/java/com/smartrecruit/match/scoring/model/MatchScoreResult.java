package com.smartrecruit.match.scoring.model;

import lombok.Data;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * 五维可解释匹配的完整输出，序列化后即为 {@code scoreDetail}（需求书 4.4）。
 *
 * <p>末尾几个字段（resumeName / jobTitle / companyName / cityMatch / calculatedAt）是
 * <b>P0 旧格式的兼容字段</b>：旧数据里只有它们，新输出里同时也给出来，
 * 这样"读旧写新"两个方向的消费者都不会因为字段增删而炸（需求书 4.5）。
 */
@Data
public class MatchScoreResult {

    /** 总分 = 五个维度得分之和（验收 4 断言这个等式，分毫不差）。 */
    private BigDecimal total;

    /** 档位 A/B/C/D/E，由 {@link #total} 按固定边界推出。 */
    private String band;

    private String bandLabel;

    /** 纯按 {@link #total} 与固定边界算出的档位，<b>未经单向闸门封顶</b>。与 {@link #band} 一起给出，便于审计。 */
    private String bandByScore;

    private String bandByScoreLabel;

    /** 档位是否被单向闸门（铁律 B）压过。 */
    private boolean gateApplied;

    /** 闸门压制的具体原因，未压制时为 null。 */
    private String gateReason;

    private List<DimensionScore> dimensions = new ArrayList<>();

    private List<RequirementScore> requirements = new ArrayList<>();

    /**
     * 缺失的<b>技能</b>名，只放技能名、与 {@code job_skill} / {@code skill_tag} 里的名字完全一致。
     *
     * <p>为什么不按需求书 4.4 的示例把"学历未达岗位要求（本科）"这类文字也塞进来：
     * 验收 7 要断言"gaps 里每个技能都在 job_skill/描述中且不在 resume_skill 中"，
     * 一旦混入非技能文案，这条断言就没法机械校验。学历/经验的缺口放在
     * {@link #gapNotes} 里，人类可读，两边都不丢。
     */
    private List<String> gaps = new ArrayList<>();

    /** 人类可读的缺口说明（技能缺失 + 学历不足 + 经验不足），并标注是否属于硬性缺口。 */
    private List<String> gapNotes = new ArrayList<>();

    /** 亮点，必须由规则真实推导，不许编造（如"技能匹配度高：命中 7/9 项岗位要求"）。 */
    private List<String> highlights = new ArrayList<>();

    /** 是否在 JD 里检测到针对评审者/AI 的祈使句（铁律 D）。 */
    private boolean promptInjectionDetected;

    /** 检测到的注入原文摘录，未检测到时为 null。 */
    private String injectionQuote;

    /** 打分模型版本号。 */
    private String modelVersion;

    /** 模型自述：这个分数能代表什么、不能代表什么（铁律 C）。 */
    private String modelNote;

    // ---------------- P0 旧格式兼容字段 ----------------

    private String resumeName;

    private String jobTitle;

    private String companyName;

    /** 旧字段：城市是否精确相等。新逻辑里为"前缀匹配是否命中"，保留字段名以免前端读不到。 */
    private boolean cityMatch;

    private Date calculatedAt;
}
